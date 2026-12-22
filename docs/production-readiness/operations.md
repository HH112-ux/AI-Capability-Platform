# v0.3 运维生产准入证据

本文记录 `codex/v0.3-operations` 对 **P7 生产配置失败保护** 与 **P4 Worker 队列、租约和积压可观测性** 的代码、测试和未验证边界。分支基于 `main` 的 `7a07d78`，不合并主线，不构成正式发布授权。目标环境部署、告警路由和容量结论仍须按本文末尾的清单另行验收。

五条工作流合入后，统一 RC1 候选 `6ad0dda` 已重新验证生产配置守卫、25 条 Prometheus 规则、隔离 Alertmanager 两种路由和 60 秒混合负载中的队列、心跳、租约及故障恢复。统一证据与最新结论见[RC1 统一候选报告](rc1-candidate.md)。

## 1. 加固结论

| 项目 | 本轮交付 | 当前结论 |
|---|---|---|
| P7 生产配置失败保护 | `PLATFORM_ENVIRONMENT=production` 时在 API 与 Worker 启动阶段校验身份、CORS、模型、计费、向量、文件扫描、隔离解析、工具主机、连接池与观测参数 | 工程加固完成，目标环境配置尚未验收 |
| P4 Worker 心跳 | Run、工作流、评测三类 Worker 写入独立数据库心跳；正常停机注销，异常失联由阈值和保留期处理 | 隔离 PostgreSQL 自动化通过 |
| P4 队列与租约指标 | V14 聚合函数统计三类任务的积压、最老年龄和过期租约；API 导出 Micrometer/Prometheus 指标 | 隔离 PostgreSQL 与真实指标端点通过 |
| P4 告警 | 7 条新增 Prometheus 规则覆盖导出失败、刷新停滞、Worker 缺失/心跳超时、积压、最老任务停滞与过期租约 | 规则语法通过，目标告警平台路由尚未验收 |

## 2. 生产配置失败保护

`ProductionConfigurationValidator` 在应用上下文创建阶段执行，发现任一不合格配置时抛出包含全部配置键的异常，阻止 API 接收流量以及 Worker 领取任务。校验逻辑不包含真实凭据，不把配置值拼入错误消息。默认 `PLATFORM_ENVIRONMENT=development` 供本地离线联调使用，生产配置缺失时保持原有开发默认值，因此不会意外绕过 `production` 模式下的检查。

| 配置域 | 生产拒绝条件 |
|---|---|
| 身份与 CORS | `platform.security.mode` 非 `jwt`；issuer 缺失、非 HTTPS、含凭据/查询/片段或指向回环地址；受众为空；CORS 来源含通配符、HTTP、路径或回环地址。显式空列表表示仅服务端调用 |
| 模型 | `stub`；OpenAI/DeepSeek 缺少密钥；OpenAI 端点非 HTTPS、含凭据/查询/片段；模型名空白；Ollama 允许列表或默认模型包含 `:cloud` / `-cloud`；连接或请求超时非正数 |
| 费用 | OpenAI/DeepSeek 模式下输入与输出费率均为 0；本地 Ollama 允许零费率 |
| 知识与文件 | Embedding 为 `stub`；clamd 扫描未启用；隔离解析器 Unix 套接字为空 |
| 出站工具 | `platform.tools.allowed-hosts` 包含 `*` |
| 数据库与观测 | Hikari 最大连接池小于 4；心跳、失联、刷新或保留期越界或比例不安全 |

`PLATFORM_SECURITY_ALLOWED_ORIGINS` 已接入 `SecurityConfiguration`，默认值保留本地前端来源以确保开发模式兼容。生产环境必须显式配置为空或改为非回环 HTTPS 来源。

Worker 与 API 执行同一校验。参考 Compose 已向两个角色传递共享配置；解析与扫描覆盖配置也把对应模式或套接字标记传给 Worker，但不额外挂载其不使用的套接字。

## 3. 队列、租约与 Worker 心跳

### 3.1 数据与权限

V14 新增：

- `platform_worker_heartbeats`：只保存 `worker_id`、`worker_kind`、`started_at`、`last_seen_at`，不含租户、用户、应用、任务标识或业务内容。
- `platform_runtime_work_metrics()`：以迁移角色拥有的 `SECURITY DEFINER` 函数跨租户聚合 Run、工作流和评测的固定状态，返回计数、最老任务年龄与过期租约数量，不返回任何明细字段。
- `platform_runtime_worker_metrics(p_stale_seconds)`：按三类 Worker 返回活跃数和最新心跳年龄，无记录时活跃数为 0、年龄为 -1。

两个函数均固定 `search_path = pg_catalog, public`，只允许可信平台会话执行，并撤销 `PUBLIC` 的 `EXECUTE`。隔离集成测试从 `platform_runtime` 会话直接读取 `ai_runs` 得到 0 行，而聚合函数可返回跨应用、跨租户计数；同时核对函数 `SECURITY DEFINER`、`search_path` 和 `PUBLIC` 权限。

### 3.2 生命周期与失败语义

Worker 服务注册自身标识和 `run`、`workflow` 或 `evaluation` 类别。独立守护调度线程按 `PLATFORM_WORKER_HEARTBEAT_INTERVAL` 在显式事务中批量 upsert 心跳，再以独立事务清理超过 `PLATFORM_WORKER_HEARTBEAT_RETENTION` 的旧记录。清理失败不会回滚刚写入的有效心跳。正常停机在任务排空后注销；异常退出留下记录，失联阈值到达后活跃数归零，保留期到达后由活跃 Worker 清理。

API 在启动后立即刷新一次，并按 `PLATFORM_METRICS_REFRESH_INTERVAL` 定时刷新。刷新失败时保留上一次快照，`platform_work_metrics_up` 置 0；下次成功后恢复。首次刷新前年龄指标为 -1，避免把未知状态误报为正常。

### 3.3 导出指标

Prometheus 名称由 Micrometer 将点转换为下划线：

| 指标 | 标签 | 含义 |
|---|---|---|
| `platform_work_backlog` | `kind`, `state` | 当前积压或在处理数量，固定 7 个组合始终存在 |
| `platform_work_oldest_age_seconds` | `kind`, `state` | 该组合最老任务的创建年龄，空集合为 0 |
| `platform_work_expired_leases` | `kind` | `RUNNING` 且租约到期的任务数 |
| `platform_worker_active` | `kind` | 心跳在失联阈值内的 Worker 数 |
| `platform_worker_heartbeat_age_seconds` | `kind` | 最新心跳年龄；无记录为 -1 |
| `platform_work_metrics_up` | 无 | 最近一次聚合刷新是否成功 |
| `platform_work_metrics_age_seconds` | 无 | 距最近一次成功刷新的秒数；未知为 -1 |

多 API 副本会导出相同的数据库全局快照。告警规则使用 `max by` 聚合，避免 `sum` 按副本数放大积压或过期租约数量。

## 4. 自动化证据

以下结果来自隔离 PostgreSQL 18.6 Testcontainers，使用非超级用户 `platform_runtime` 访问业务表，并由 `platform_migrator` 执行 V1 至 V14。测试不读取真实 `.env`、模型密钥或 IdP 凭据。

| 验证 | 结果 |
|---|---|
| `PlatformSecurityPropertiesTest` | 4 项通过：CORS 默认值、规范化、空列表环境绑定和非法来源拒绝 |
| `ProductionConfigurationValidatorTest`、`PlatformObservabilityPropertiesTest` | 12 项通过：开发模式跳过、完整生产配置通过、逐类弱配置聚合拒绝、错误不回显凭据与观测间隔约束 |
| `RuntimeOperationalMetricsTest` | 2 项通过：固定标签、首次失败、刷新失败保留旧快照和恢复状态转换 |
| `WorkerServiceTest`、`WorkflowWorkerServiceTest`、`EvaluationWorkerServiceTest` | 原有排空与续租测试继续通过，并覆盖三类 Worker 注册与注销 |
| `RuntimeOperationalMetricsIntegrationTest` | 1 项通过：V14 迁移、三类任务聚合、跨应用/跨租户计数、RLS 隔离、过期租约、心跳写入/失联/注销/清理、Micrometer 与 `/actuator/prometheus` 导出 |
| 全量 `clean verify` | 97 项通过：49 项 PostgreSQL 集成测试、48 项单元与专项测试，零失败、零错误、零跳过 |
| `dev/check-backup-restore.py` | 隔离演练通过：216139 字节自定义归档包含 V1 至 V14、V14 表与聚合函数；全新 PostgreSQL 18.6 恢复后历史、所有权、ACL、文件、向量与检索一致，恢复 API 导出 `platform_work_metrics_up 1` |
| Prometheus 规则 | 本分支 `promtool check rules` 校验 21 条规则成功。统一 RC1 候选已合并扫描告警，共 25 条规则校验通过，并完成隔离 Alertmanager 路由演练 |
| Compose 覆盖配置 | 主配置叠加 parser 与 clamd 通过 `docker compose config -q` |

最终分支提交前执行的集中命令为：

```bash
TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock \
  ./mvnw -B -ntp clean verify
```

上述命令在 JDK 25 与 Colima PostgreSQL 18.6 隔离容器中执行。V14 逻辑备份恢复演练使用本分支构建的候选镜像，在全新隔离 PostgreSQL 18.6 实例完成，不读取本机 `.env`、真实模型密钥或 IdP 凭据。

全量结果与未验证范围同步记录在[工程进度](../progress.md)；本分支结果绑定其提交树，不替代后续最终发布候选在新镜像摘要上的全量验收。

## 5. 未验证范围与下一步

以下项目仍阻止正式生产放行：

- 在目标 IdP 上验证生产 issue 来源、受众、公钥轮换、租户/应用停用与撤权传播。
- 使用目标标注语料和真实模型验证质量、时延、限额、失败降级及费用账单对账。
- 在目标规格上执行容量、长稳、突发流量、数据库故障和多副本 Worker 故障注入，校准积压、心跳与租约阈值。
- 将 Prometheus 连接到目标告警平台，验证路由、去重、静默、升级和值班通知内容；当前仅完成规则语法与指标导出。
- 验证目标部署清单确实注入 `PLATFORM_ENVIRONMENT=production`、全部共享配置和秘密，并保留弱配置失败启动的预发布记录。
- 验证 V14 从真实存量规模升级与恢复的锁和耗时，以及定时备份、WAL/PITR、异地副本和恢复后实际 Worker 心跳写入与判活。
- 对目标容器执行 seccomp/AppArmor、恶意文件样本、真实 clamd 特征库和资源耗尽验收。

达到上述条件后，由发布工程工作流在最终候选提交与镜像摘要上重新执行全量验证，并在 P1 至 P8 放行评审通过、用户明确授权后才可发布正式版本。
