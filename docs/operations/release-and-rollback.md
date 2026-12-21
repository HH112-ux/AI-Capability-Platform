# 发布与回滚手册

本文面向 v0.2 基线及其后续发布版本，规定制品固定、发布顺序、数据库迁移、流量切换、回滚和人工核对步骤。实际生产发布仍需满足[发布候选验收与 Go/No-Go](../release-readiness.md)中尚未关闭的条件。发布动作必须由获得授权的发布负责人执行。

## 基线与制品

v0.2 已完成并合入 `main`，当前 v0.3 工作以 `main` 的 `7a07d78` 为基线。v0.3 数据安全加固仍在独立分支验证，正式生产发布尚未执行。

| 项目 | 要求 |
|---|---|
| 源码提交 | 记录完整 Git 提交和候选分支，不在工作区有未提交改动时发布 |
| 容器镜像 | 使用不可变标签和镜像摘要，禁止用浮动 `:latest` 作为生产回滚依据 |
| 应用版本 | 当前 POM 版本仍为 `0.1.0-SNAPSHOT`，正式生产发布前需由维护者确定发布版本并单独提交 |
| 数据库 | PostgreSQL 18.6，Flyway V1 至 V13。V11 新增文档 ACL 与代次映射，V12 新增文件对象，V13 新增向量表及可选 pgvector 索引 |
| 运行制品 | 同一镜像承担 API、Worker 和解析服务三种入口 |
| 证明文件 | 记录镜像摘要、Maven SBOM、镜像 SBOM、合规核对结果和被测提交 |

候选分支在 `0f3f319` 的本地全量构建为 78 项测试全部通过。发布时应在目标发布提交上重新运行全量验证并以远端 CI 结果为准，不能把开发分支专项结果直接当作生产放行证据。

## 生产配置前置检查

当前应用默认值面向本地联调，`PLATFORM_SECURITY_MODE` 默认 `development`，`PLATFORM_MODEL_MODE` 默认 `stub`。候选版本尚未增加按环境名触发的失败启动保护，因此发布负责人必须在启动前逐项核对以下配置，并在上线门槛中保留该项缺口。

| 配置 | 生产要求 |
|---|---|
| `PLATFORM_SECURITY_MODE` | `jwt` |
| `PLATFORM_SECURITY_ISSUER_URI` | 目标 IdP 的 HTTPS OIDC 发行方 |
| `PLATFORM_SECURITY_AUDIENCE` | 目标 IdP 为本 API 分配的受众 |
| `PLATFORM_MODEL_MODE`、模型与端点 | 经批准的云端或本地模型，禁止 `stub` |
| `PLATFORM_KNOWLEDGE_EMBEDDING_MODE` | 按数据边界选择 `disabled`、`openai` 或 `ollama`，禁止 `stub` |
| `PLATFORM_KNOWLEDGE_SCAN_MODE` | 对不可信上传启用 `clamd`。宿主机 clamd 使用 `compose.clamd.yaml`，容器化 clamd 使用 `compose.clamd-container.yaml`；确认官方特征库版本与受控刷新链路、套接字权限和容量 |
| 解析器隔离 | 默认启用 `compose.parser.yaml` 中的自定义 seccomp。生产 Linux 主机还应安装并加载 `ops/security/apparmor/ai-capability-platform-parser`，叠加 `compose.parser-apparmor.yaml` |
| 数据库口令 | 三个独立角色和随机口令，由部署平台秘密注入 |
| 模型与向量凭据 | 运行时秘密注入，禁止进入 Compose 文件、镜像、仓库和日志 |
| 指标令牌 | 独立监控身份，具备 `platform.metrics.read`，限制抓取来源和轮换周期 |
| 工具出站白名单 | 只列已批准主机，避免开放所有 HTTPS 目标 |

上线前执行配置静态检查和合成请求验证。检查日志和错误响应，确认不会输出模型密钥、数据库口令或完整令牌。

## 发布前门槛

1. 在冻结的发布提交上运行 `./mvnw -B -ntp clean verify`，确认测试数量、零失败、零跳过，并保存被测提交。
2. 确认远端 CI 通过，`./scripts/generate-compliance.sh --check` 与已提交 SBOM 和许可证清单一致。
3. 构建新的不可变镜像，运行 `python3 dev/check-parser.py <镜像>`，确认错误文件、解析器停机、无写入、健康状态和恢复通过。
4. 在加载 AppArmor profile 的目标 Linux 主机运行 `python3 dev/check-file-hardening.py --image <镜像>`，确认 seccomp、AppArmor、容器限额、压缩炸弹、槽位耗尽、停机恢复和指标。
5. 使用真实 ClamAV 镜像运行 `python3 dev/check-clamd.py --image <镜像> --clamd-image <clamd镜像>`，确认真实特征库拒绝 EICAR、干净文件入库、停机 fail-closed、恢复和扫描指标。
6. 运行 `python3 dev/check-graceful-shutdown.py`，确认真实终止信号下 Worker 排空、续租和幂等行为。
7. 在隔离 PostgreSQL 上运行 `python3 dev/check-backup-restore.py --image <镜像>` 和 `python3 dev/check-backup-automation.py`，确认逻辑备份、加密定时备份、异地上传器握手和恢复一致。
8. 运行 `python3 dev/check-pitr.py --image <PostgreSQL 18 + pgvector 镜像>`，确认 WAL 归档、指定时间恢复、pgvector 版本、HNSW 索引、近邻排序、文件哈希和 ACL。
9. 验证 V10 存量库升级至 V13、并发撤权、审批恢复、幂等重试和 pgvector 路径。专项结果需绑定被测提交。
10. 完成目标 IdP、真实模型费用与质量、目标语料评测、容量与负载测试。当前这些项目仍是生产放行阻塞项。
11. 生成并审阅发布镜像级 SBOM，确认基础镜像、系统包、许可证和漏洞数据库日期。

## 发布步骤

1. **记录当前状态。** 记录现网镜像摘要、Git 提交、API 与 Worker 副本数、数据库 Flyway 版本、当前告警和容量水位。
2. **停止改变量。** 冻结发布窗口，避免同时修改应用绑定、模型配置、索引代次和大批数据导入。
3. **创建并验证备份。** 按[备份与恢复](backup-restore.md)执行加密逻辑备份并确认异地上传器成功；核对基础备份与连续 WAL 归档可用，并在隔离实例完成恢复或时间点演练。不要只用“备份命令成功”判断可恢复。
4. **执行数据库迁移。** Compose 中 API 与 Worker 都启用 Flyway。受控发布时先启动一个 API 实例完成 V11 至 V13 迁移，确认 `flyway_schema_history` 全部成功后再启动其余 API 和 Worker。可在迁移完成后的其他副本设置 `SPRING_FLYWAY_ENABLED=false`，避免并发重复校验。迁移期间观察锁等待和耗时。
5. **发布 API。** 使用新镜像摘要分批替换 API，等待 `/actuator/health/readiness` 返回 `UP` 后再接入流量。若有负载均衡或网关，先完成实例注册，再开始灰度请求。
6. **发布 Worker。** 对旧 Worker 发送 `SIGTERM`，让其在应用 30 秒排空窗口内停止领取并完成或释放任务，编排宽限期至少 75 秒。确认新 Worker 正常领取后再调整旧实例数量。
7. **发布解析服务。** 启用 `compose.parser.yaml` 或等效编排。确认解析容器为非 root、只读根文件系统、无网络、丢弃能力，并设置 CPU、内存、PID 和临时目录上限。生产 Linux 主机先加载 AppArmor profile 再叠加 `compose.parser-apparmor.yaml`，确认容器实际处于 enforce 模式，不能静默降级为未受限启动。
8. **发布文件扫描。** 启用 `compose.clamd-container.yaml` 或经批准的本机 clamd。按[文件安全说明](../../ops/security/README.md)确认固定基础镜像摘要、官方特征库版本与刷新流程、容器隔离、套接字最小权限和 `/actuator/prometheus` 中 `knowledge_scan_*` 指标。clamd 不可用时上传必须返回 503，禁止绕过扫描。
9. **运行非计费冒烟。** 使用隔离测试应用、离线或批准的低成本模型验证健康、鉴权、一次生成、一篇干净 Markdown 上传与检索、隔离 EICAR 拒绝、拒绝未授权文档和监控抓取。生产冒烟不应触发真实写入工具或产生未核算外部费用。
10. **观察窗口。** 至少观察错误率、平均延迟、连接池、解析槽位、扫描槽位与失败计数、JVM、磁盘、队列聚合年龄和 Worker 日志。记录结论后再扩大流量。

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

回滚优先级依次为停止继续放量、关闭受影响入口、部署修复版本、恢复上一兼容制品、恢复备份。所有操作记录时间、提交、镜像摘要、数据库版本、影响数据和人工批准。

## 应用回滚与数据库边界

数据库迁移只向前执行。Flyway 已应用的 V11 至 V13 不得删除记录、修改校验和或依赖未交付的逆向脚本。常规应用回滚保留现有数据库结构，部署与当前数据模型兼容的上一制品。

在隔离 PostgreSQL 18.6 上已完成一次兼容性检查。候选镜像对应迁移将空库升级到 V13，随后从 `ff79d68` 构建的旧版 `main` 程序连接同一数据库，`/actuator/health` 返回健康，数据库版本保持 V13。该检查证明增量表结构允许旧程序启动，不代表旧程序具备等价的权限和功能语义。

| 目标制品 | 兼容性边界 |
|---|---|
| 同一 v0.2 发布链内较新的修复版本 | 优先回滚目标，前提是确认迁移、认证、ACL 和审批修复均与该版本兼容 |
| `ff79d68` 等不含 V11 的主线版本 | 不识别 `readers` ACL 和 V12 文件对象。只要受限文档或新文件数据存在，直接回滚可能扩大文档可见范围并丢失新功能。必须屏蔽知识接口或先恢复到升级前备份 |
| 任意早于当前安全修复的版本 | 可能重新暴露已修复的 JWT、运行期停用或审批漏洞。需要安全负责人书面批准并限制入口 |

生产环境尚无已验证的上一 v0.2 制品，首次从 `main` 升级后不能把直接回滚到 `main` 当作完整回滚方案。若发布发现 ACL 或权限问题，应停止流量并部署前向修复。需要回到升级前数据状态时，按备份恢复手册在独立数据库验证后切换连接。

## 数据库回滚与恢复

1. 停止 API 和 Worker，禁止新请求和队列领取。
2. 记录故障时间点、当前 WAL 位置、最后成功备份和可能发生的外部调用。
3. 根据批准 RPO 选择逻辑备份或基础备份加连续 WAL，在隔离 PostgreSQL 18.6 实例恢复到新数据库，不覆盖现场证据。目标时间点恢复按[备份目录说明](../../ops/backup/README.md)配置 `restore_command` 与 `recovery_target_time`。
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
- [发布候选验收与 Go/No-Go](../release-readiness.md)
- [开源合规与依赖证明](../compliance/README.md)
