# 发布与回滚手册

本文面向 v0.3.0 及其后续发布版本，规定制品固定、发布顺序、数据库迁移、流量切换、回滚和人工核对步骤。v0.3.0 是开源源码与 GitHub Release，目标环境的生产准入仍由部署方按[发布候选验收与 Go/No-Go](../release-readiness.md)及自身制度完成。生产发布动作必须由获得授权的发布负责人执行。

## 基线与制品

v0.2 阶段已补发为 [v0.2.0 Release](https://github.com/HH112-ux/AI-Capability-Platform/releases/tag/v0.2.0)。`v0.3.0` 以 v0.2 合并基线 `7a07d78` 为起点，汇集 RC1 与 RC2 工作流，于 2026-12-22 合入 `main`、创建带注释标签 `v0.3.0` 并发布 GitHub Release。被验证的 RC2 应用代码提交为 `e69e052df24dd71ab69b1772ff5bf20c92c6031a`，本地验证镜像为 `ai-capability-platform:0.3.0-rc2-e69e052`，单平台 manifest digest 为 `sha256:a9d83141b97e8b067679079540fb5ab305979e1a6676830f2ddf7195492d1708`。正式发布提交仅更新发布文档与验证脚本，不改变应用代码或 `Dockerfile`。

v0.3.0 的开源发布不包含官方容器镜像、生产注册表推送或正式 KMS/HSM 与 Sigstore 签名。部署方若用于生产，需在自身环境完成目标 IdP、真实模型质量与费用、容量、监控路由、灾备与文件安全验收，并按自身制度构建、推送和签名不可变镜像。

| 项目 | 要求 |
|---|---|
| 源码提交 | 记录完整 Git 提交和候选分支，不在工作区有未提交改动时发布 |
| 容器镜像 | 使用不可变标签和镜像摘要，禁止用浮动 `:latest` 作为生产回滚依据 |
| 应用版本 | `pom.xml` 版本为 `0.3.0`，已创建正式标签 `v0.3.0`；部署方仍需记录自身构建的不可变镜像摘要 |
| 数据库 | PostgreSQL 18.6，Flyway V1 至 V16。V11 新增文档 ACL 与代次映射，V12 新增文件对象，V13 新增向量表及可选 pgvector 索引，V14 新增 Worker 心跳表与运行时聚合函数，V15 新增个人访问决定表，V16 新增 IdP 撤权事件元数据与唯一约束 |
| 运行制品 | 同一镜像承担 API、Worker 和解析服务三种入口 |
| 证明文件 | 记录最终提交、部署方构建的镜像 manifest digest、Maven SBOM、镜像 SBOM、新鲜漏洞报告、正式签名与验签记录、全量测试结果 |

RC2 被测应用提交 `e69e052df24dd71ab69b1772ff5bf20c92c6031a` 通过 152 项 `clean verify`、81 项 Python 契约测试、42 条 Prometheus 规则校验与隔离演练，完整证据见[RC2 开源发布候选与部署自验说明](../production-readiness/rc2-candidate.md)。发布前冻结的最终提交已复跑全量验证并通过远端 CI；部署方使用自身构建的镜像时仍须完成目标环境验收。

### 当前开发分支（R0）迁移边界

`codex/v0.4-integration` 的 R0 最小范围在 v0.3.0 的 V1–V16 基础上追加 `V17__generic_object_storage.sql`（通用对象元数据、对象字节与文档修订链接）和 `V18__asynchronous_ingestion.sql`（异步入库任务、租约领取与续租函数）。迁移只向前执行，不提供逆向删除脚本；V17/V18 表保留强制 RLS 和运行账号最小权限。

回滚到 v0.3.0 程序时不能删除 V17/V18 或改写迁移历史。旧程序可以启动在包含新增表的数据库上，但不会读取通用对象路径中由新版写入的原件，也不识别异步上传任务状态；若新版本已通过通用对象路径保存原件，应使用前向修复或恢复与该版本兼容的备份，不应直接把旧程序作为完整回滚方案。

## 生产配置前置检查

应用默认值仍面向本地联调，`PLATFORM_ENVIRONMENT` 默认 `development`，`PLATFORM_SECURITY_MODE` 默认 `development`，`PLATFORM_MODEL_MODE` 默认 `stub`。当部署设置 `PLATFORM_ENVIRONMENT=production` 时，`ProductionConfigurationValidator` 会在 API 和 Worker 启动阶段校验以下配置；任何一项不满足都会在开始接收流量或领取任务前拒绝启动，并一次性报告所有不合格配置键。错误消息只包含配置键和约束，不回显模型密钥、数据库口令或完整 URL。

| 配置 | 生产要求 |
|---|---|
| `PLATFORM_ENVIRONMENT` | 必须为 `production` 才能启用严格启动保护；`development` 仅供本地联调 |
| `PLATFORM_SECURITY_MODE` | `jwt` |
| `PLATFORM_SECURITY_ISSUER_URI` | 目标 IdP 的非回环 HTTPS OIDC 发行方，不含凭据、查询参数或片段 |
| `PLATFORM_SECURITY_AUDIENCE` | 目标 IdP 为本 API 分配的非空受众 |
| `PLATFORM_SECURITY_ALLOWED_ORIGINS` | 空列表表示仅服务端调用；非空时只能是 HTTPS 非回环来源，禁止通配符与本地 HTTP 默认值 |
| `PLATFORM_MODEL_MODE`、模型与端点 | 经批准的 `openai`、`deepseek` 或本地 `ollama`，禁止 `stub`；云端模式必须配置密钥，OpenAI 端点必须是无内嵌凭据的 HTTPS URL；Ollama 禁止 `:cloud` 或 `-cloud` 模型 |
| `PLATFORM_BILLING_*` | 云端 `allowedModels` 中每个模型均要求正输入和正输出费率，显式 `0/0` 不能作为云端免费价格；本地 Ollama 允许确认零费率 |
| `PLATFORM_KNOWLEDGE_EMBEDDING_MODE` | 按数据边界选择 `disabled`、`openai` 或 `ollama`，禁止 `stub` |
| `PLATFORM_KNOWLEDGE_SCAN_MODE` | 对不可信上传启用 `clamd`。宿主机 clamd 使用 `compose.clamd.yaml`，容器化 clamd 使用 `compose.clamd-container.yaml`；确认官方特征库版本与受控刷新链路、套接字权限和容量 |
| `PLATFORM_KNOWLEDGE_SCAN_MAXIMUM_SIGNATURE_AGE` | 特征库最大年龄，默认 `72h`，有效范围 1 秒至 7 天。两种 clamd Compose 覆盖文件均向 API 与 Worker 传递该变量，特征库过期或未来时间时上传 fail-closed |
| `PLATFORM_KNOWLEDGE_PARSER_SOCKET` | 必须配置隔离解析服务的绝对 Unix 套接字路径 |
| 解析器隔离 | 默认启用 `compose.parser.yaml` 中的自定义 seccomp。生产 Linux 主机还应安装并加载 `ops/security/apparmor/ai-capability-platform-parser`，叠加 `compose.parser-apparmor.yaml` |
| `PLATFORM_TOOL_ALLOWED_HOSTS` | 只列已批准主机，禁止 `*` 通配符 |
| `PLATFORM_DATABASE_POOL_SIZE` | 至少为 4；仍须结合 API、Worker 副本数和数据库 `max_connections` 评估总量 |
| `PLATFORM_WORKER_HEARTBEAT_INTERVAL`、`PLATFORM_WORKER_STALE_THRESHOLD`、`PLATFORM_METRICS_REFRESH_INTERVAL`、`PLATFORM_WORKER_HEARTBEAT_RETENTION` | 在支持范围内且满足失联阈值至少为心跳间隔 2 倍、保留期至少为失联阈值 2 倍 |
| 数据库口令 | 三个独立角色和随机口令，由部署平台秘密注入 |
| 模型与向量凭据 | 运行时秘密注入，禁止进入 Compose 文件、镜像、仓库和日志 |
| 指标令牌 | 独立监控身份，具备 `platform.metrics.read`，限制抓取来源和轮换周期 |
| 监控抓取 | 独立监控身份具备 `platform.metrics.read`，确认 V14 聚合指标可见且 Worker 心跳能写入 |

API 与 Worker 都执行同一组生产配置校验。即使文件扫描和解析动作仅由 API 执行，Worker 配置也应保持相同值，避免部署模板只更新一个角色。`compose.parser.yaml` 与两种 clamd 覆盖文件已向 Worker 传播相应模式、套接字与特征库时效参数以满足统一启动保护，但不为 Worker 挂载解析或扫描套接字。

上线前在预发布环境以 `PLATFORM_ENVIRONMENT=production` 启动一次 API 和 Worker，核对弱配置拒绝启动及错误日志不含秘密，再执行合成请求验证。

## 发布前门槛

1. 在冻结的发布提交上运行 `./mvnw -B -ntp clean verify`，确认测试数量、零失败、零跳过，并保存被测提交。
2. 确认远端 CI 通过，`./scripts/generate-compliance.sh --check` 与已提交 SBOM 和许可证清单一致。
3. 构建新的不可变镜像，运行 `python3 dev/check-parser.py <镜像>`，确认错误文件、解析器停机、无写入、健康状态和恢复通过。
4. 在加载 AppArmor profile 的目标 Linux 主机运行 `python3 dev/check-file-hardening.py --image <镜像>`，确认 seccomp、AppArmor、容器限额、压缩炸弹、槽位耗尽、停机恢复和指标。
5. 使用真实 ClamAV 镜像运行 `python3 dev/check-clamd.py --image <镜像> --clamd-image <clamd镜像>`，确认真实特征库拒绝 EICAR、干净文件入库、停机 fail-closed、恢复和扫描指标。
6. 运行 `python3 dev/check-graceful-shutdown.py`，确认真实终止信号下 Worker 排空、续租和幂等行为。
7. 在隔离 PostgreSQL 上运行 `python3 dev/check-backup-restore.py --image <镜像>` 和 `python3 dev/check-backup-automation.py`，确认逻辑备份、加密定时备份、异地上传器握手和恢复一致。
8. 运行 `python3 dev/check-pitr.py --image <PostgreSQL 18 + pgvector 镜像>`，确认 WAL 归档、指定时间恢复、pgvector 版本、HNSW 索引、近邻排序、文件哈希和 ACL。
9. 验证 V10 存量库升级至 V16、并发撤权、审批恢复、幂等重试、IDP 事件幂等/乱序和 pgvector 路径。专项结果需绑定被测提交。
10. 验证 V14、V15 与 V16 的迁移路径、生产配置失败保护、Worker 心跳、队列与过期租约指标以及全部 42 条 Prometheus 规则。
11. 完成目标 IdP、真实模型费用与质量、目标语料评测、容量与负载测试。这些项目属于部署方生产自验范围，不阻断开源平台发布。
12. 生成并审阅发布镜像级 SBOM，确认基础镜像、系统包、许可证和漏洞数据库日期。
13. 使用 `./scripts/generate-image-vulnerability-report.sh <镜像引用>` 刷新公开漏洞库并执行漏洞门禁，确认 `CRITICAL` 与 `HIGH` 为 0；对剩余 `MEDIUM`/`LOW` 取得安全负责人书面风险接受或完成修复。
14. 使用 `./scripts/generate-image-sbom.sh <镜像引用>` 与 `--check` 生成并复现镜像 SBOM，确认组件数和许可证未知项符合预期。
15. 将授权镜像推送至生产注册表，记录不可变 `@sha256:` 摘要，使用正式签名密钥签名并按照批准策略完成 `cosign verify`；不得仅对可变标签验签。
16. 使用 `python3 dev/check-stability.py --image <镜像> --seconds <时长> --clients <并发> --output-dir <新目录>` 执行混合负载与故障注入，保留原始分母、延迟、资源与恢复报告。本地合成测量不得表述为目标生产容量。
17. 使用 `python3 dev/check-alert-routing.py` 校验 Prometheus 规则与隔离 Alertmanager 路由，并在目标环境完成真实值班渠道的触发演练。

## 镜像签名与不可变摘要

`Dockerfile` 默认固定构建与运行基础镜像摘要，运行阶段在构建时安装 Ubuntu 24.04 更新，并通过 OCI 标签写入版本与 `VCS_REF`。构建发布镜像时使用：

```bash
docker build --pull=false \
  --build-arg VERSION=0.3.0 \
  --build-arg VCS_REF="$(git rev-parse HEAD)" \
  -t <授权注册表>/<项目>:0.3.0 .
```

推送后读取注册表返回的 `Docker-Content-Digest`，将其记录为唯一发布摘要。部署方正式生产发布应使用 KMS、HSM、受控 CI 私钥或 GitHub Actions OIDC + Sigstore keyless 策略签名该摘要，并启用透明日志或经安全负责人书面批准的离线签名策略。不得将一次性验证密钥或本地验证公钥用于正式发布；v0.3.0 开源发布本身未执行官方镜像签名。

## 发布步骤

1. **记录当前状态。** 记录现网镜像摘要、Git 提交、API 与 Worker 副本数、数据库 Flyway 版本、当前告警和容量水位。
2. **停止改变量。** 冻结发布窗口，避免同时修改应用绑定、模型配置、索引代次和大批数据导入。
3. **创建并验证备份。** 按[备份与恢复](backup-restore.md)执行加密逻辑备份并确认异地上传器成功；核对基础备份与连续 WAL 归档可用，并在隔离实例完成恢复或时间点演练。不要只用“备份命令成功”判断可恢复。
4. **执行数据库迁移。** Compose 中 API 与 Worker 都启用 Flyway。受控发布时先启动一个 API 实例完成 V11 至 V16 迁移，确认 `flyway_schema_history` 全部成功后再启动其余 API 和 Worker。可在迁移完成后的其他副本设置 `SPRING_FLYWAY_ENABLED=false`，避免并发重复校验。迁移期间观察锁等待和耗时。
5. **发布 API。** 使用新镜像摘要分批替换 API，并在接入流量前执行 `cosign verify` 确认镜像摘要与正式签名一致，等待 `/actuator/health/readiness` 返回 `UP` 后再接入流量。若有负载均衡或网关，先完成实例注册，再开始灰度请求。
6. **发布 Worker。** 对旧 Worker 发送 `SIGTERM`，让其在应用 30 秒排空窗口内停止领取并完成或释放任务，编排宽限期至少 75 秒。确认新 Worker 正常领取后再调整旧实例数量。
7. **发布解析服务。** 启用 `compose.parser.yaml` 或等效编排。确认解析容器为非 root、只读根文件系统、无网络、丢弃能力，并设置 CPU、内存、PID 和临时目录上限。生产 Linux 主机先加载 AppArmor profile 再叠加 `compose.parser-apparmor.yaml`，确认容器实际处于 enforce 模式，不能静默降级为未受限启动。
8. **发布文件扫描。** 启用 `compose.clamd-container.yaml` 或经批准的本机 clamd。按[文件安全说明](../../ops/security/README.md)确认固定基础镜像摘要、官方特征库版本与刷新流程、容器隔离、套接字最小权限和 `/actuator/prometheus` 中 `knowledge_scan_*` 指标。clamd 不可用时上传必须返回 503，禁止绕过扫描。
9. **运行非计费冒烟。** 使用隔离测试应用、离线或批准的低成本模型验证健康、鉴权、一次生成、一篇干净 Markdown 上传与检索、隔离 EICAR 拒绝、拒绝未授权文档和监控抓取。生产冒烟不应触发真实写入工具或产生未核算外部费用。
10. **观察窗口。** 至少观察错误率、平均延迟、连接池、解析槽位、扫描槽位与失败计数、JVM、磁盘、任务积压、最老任务年龄、过期租约、Worker 心跳与日志。记录结论后再扩大流量。

## 停机与排空

API 使用 Spring 优雅停机，Web 请求最多等待 30 秒。Worker 收到终止信号后停止领取，已受理的 Run、工作流和评测最多等待 30 秒，超时后强制中断并再等待 5 秒。Run 租约在任务完成前持续续租，Compose 为 API、Worker 配置 75 秒停止宽限期。

编排平台必须显式设置不低于 75 秒的终止宽限期，并先摘除 API 流量或延迟发送终止信号。负载均衡摘除与进程收到信号之间应有足够时间，避免新请求进入正在停止的实例。超过应用窗口仍未结束的外部调用可能已经发出，必须依据 `ai_run_attempts`、工作流步骤和上游请求标识核对，不能直接假定未发生副作用。

不要对生产数据库执行 `docker compose down -v`。该命令会删除命名卷和保留的数据。

## 回滚决策

以下情况由发布负责人决定停止放量或回滚：

- 跨租户、应用或文档 ACL 越权，或查询到不应访问的内容。
- 重复执行外部业务动作、重复结算、幂等键冲突失控或审批状态错误。
- 数据库迁移引入锁阻塞、数据损坏或无法在窗口内完成升级。
- 5xx 比例、延迟、连接池或解析失败持续超出批准阈值。
- 新版本安全修复回退或关键依赖异常。
- 镜像摘要与正式签名不匹配、签名无法验证或漏洞门禁超出批准阈值。

回滚优先级依次为停止继续放量、关闭受影响入口、部署修复版本、恢复上一兼容制品、恢复备份。所有操作记录时间、提交、镜像摘要、数据库版本、影响数据和人工批准。

## 应用回滚与数据库边界

数据库迁移只向前执行。Flyway 已应用的 V11 至 V16 不得删除记录、修改校验和或依赖未交付的逆向脚本。V15 或 V16 未提交时，确认事务回退、V14 聚合函数可用、历史和业务数据一致，排除冲突再重试。V15/V16 成功后保留个人决定表、IdP 事件元数据和审计历史，只能使用执行相同撤权规则的兼容制品恢复流量。恢复历史备份后必须补齐备份时点至切换时的撤权、停用与恢复决定，复验旧令牌、旧任务和重复 IdP 事件被阻止。

在隔离 PostgreSQL 18.6 上已完成一次兼容性检查。候选镜像对应迁移将空库升级到 V13，随后从 `ff79d68` 构建的旧版 `main` 程序连接同一数据库，`/actuator/health` 返回健康，数据库版本保持 V13。该检查证明增量表结构允许旧程序启动，不代表旧程序具备等价的权限和功能语义。

| 目标制品 | 兼容性边界 |
|---|---|
| v0.2 的 7a07d78/`v0.2.0` 或更早版本 | 不识别 V15/V16 撤权同步与 V14 心跳，禁止直接恢复流量或启动旧 Worker |
| 早期 v0.3 候选 | 必须核对重试前权限复核、费率、预算、扫描门槛、V16 IdP 事件同步和待对账项。停入口并排空 Worker，无法证明等价时优先前向修复 |
| `ff79d68` 等不含 V11 的主线版本 | 不识别 `readers` ACL 和 V12 文件对象。只要受限文档或新文件数据存在，直接回滚可能扩大文档可见范围并丢失新功能。必须屏蔽知识接口或先恢复到升级前备份 |
| 任意早于当前安全修复的版本 | 可能重新暴露已修复的 JWT、运行期停用或审批漏洞。需要安全负责人书面批准并限制入口 |

生产环境尚无经验证的上一 v0.2 容器制品，首次从 `main` 升级后不能把直接回滚到旧 `main` 当作完整回滚方案。若发布发现 ACL 或权限问题，应停止流量并部署前向修复。需要回到升级前数据状态时，按备份恢复手册在独立数据库验证后切换连接。

## 数据库回滚与恢复

1. 停止 API 和 Worker，禁止新请求和队列领取。
2. 记录故障时间点、当前 WAL 位置、最后成功备份和可能发生的外部调用。
3. 根据批准 RPO 选择逻辑备份或基础备份加连续 WAL，在隔离 PostgreSQL 18.6 实例恢复到新数据库，不覆盖现场证据。目标时间点恢复按[备份目录说明](../../ops/backup/README.md)配置 `restore_command` 与 `recovery_target_time`。回滚目标镜像同样必须按不可变摘要验签。
4. 核对 `pg_is_in_recovery()` 已为 `false`，并检查 Flyway 版本、表数量、RLS、文档 ACL、文件对象哈希、pgvector 扩展、HNSW 索引、近邻结果和预算账本。
5. 核对备份或恢复时点之后的外发模型、工具和工作流审批。对可能已经产生的副作用进行人工对账，再决定是否重新调度。
6. 切换数据源并启动单个 API 完成健康和权限抽检，再启动 clamd、解析服务与 Worker。
7. 将恢复时点、WAL 位置、丢失数据窗口、外部调用差异、资源清理和重新开放流量时间写入事故记录。

## 发布完成记录

发布完成后记录以下信息并归档到发布记录或变更单：

- 发布分支、提交、镜像摘要、发布版本。
- 本地全量测试、远端 CI、合规检查和各项演练对应提交。
- 数据库升级前后版本、迁移耗时和备份标识。
- 灰度范围、观察指标、异常与处置。
- 未关闭的生产阻塞项、批准人和下一次复审时间。

相关文档：

- [监控、指标与告警](monitoring.md)
- [备份与恢复](backup-restore.md)
- [v0.3 运维生产就绪证据](../production-readiness/operations.md)
- [发布候选验收与 Go/No-Go](../release-readiness.md)
- [开源合规与依赖证明](../compliance/README.md)
