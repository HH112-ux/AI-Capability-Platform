# 发布候选验收与 Go/No-Go

本文保留 `codex/v0.2-release-candidate` 的集中验证结果，并记录 v0.3 各功能分支新增的加固证据、真实模型与 IdP 验收边界、生产发布风险和放行条件。发布决策必须绑定具体提交、镜像摘要和证据版本，不能用较早分支或单个工作流的专项结果替代最终候选验收。

本页保留 v0.2 候选与 v0.3 各功能分支的历史证据。本项目是**开源通用 AI 能力平台**：`v0.3.0` 已于 2026-12-22 合并 `main`、创建标签并发布 GitHub Release；被测应用代码为 RC2 集成的 `e69e052df24dd71ab69b1772ff5bf20c92c6031a`（本地候选镜像 `ai-capability-platform:0.3.0-rc2-e69e052`，`sha256:a9d83141b97e8b067679079540fb5ab305979e1a6676830f2ddf7195492d1708`），发布提交只更新发布文档与验证脚本。目标 IdP、授权语料与账单、目标容量与监控、异地灾备/KMS、目标内核与部署配置等属于部署方自验范围；详见[RC2 开源发布候选与部署自验说明](production-readiness/rc2-candidate.md)。以下 RC1 与 v0.2 记录保留为历史：v0.3 RC1 统一候选位于 `codex/v0.3-candidate`（`6ad0dda`，镜像 `sha256:034d26dd...`），其历史报告见[RC1 统一候选与生产预准入报告](production-readiness/rc1-candidate.md)与[发布工程与供应链准入证据](production-readiness/release-engineering.md)。v0.2 阶段亦已补发 [v0.2.0 Release](https://github.com/HH112-ux/AI-Capability-Platform/releases/tag/v0.2.0)。

## 结论摘要

| 决策对象 | 结论 | 含义 |
|---|---|---|
| 受控内部联调与候选验收 | **GO** | 候选代码、隔离数据库、候选镜像、解析隔离、真实信号停机、备份恢复、告警规则和合规产物均有可复现证据 |
| v0.3 RC1 统一候选 | **工程候选 GO，生产 NO-GO** | `6ad0dda` 与镜像 `034d26dd...` 通过 145 项全量自动化、全部本地隔离演练、稳定性和本地供应链门禁。目标 IdP、真实模型质量与费用、目标容量、值班告警、异地灾备与正式签名信任根仍未关闭 |
| 合并到 `main` 形成新区块基线 | **已合入** | 交付提交 `a4b9db0` 已通过远端 CI，并取得明确合并授权后快进合入 `main`。该结论不构成正式生产发布批准 |
| v0.3 数据安全分支加固 | **分支内通过** | `codex/v0.3-data-security` 的 P5/P6 仓库内加固、全量测试和隔离演练通过。目标环境灾备、内核组合、特征库更新与最终候选证据尚未关闭，不构成合并或发布授权 |
| v0.3.0 开源正式发布 | **已发布** | 2026-12-22 合并 `main` 并创建标签 `v0.3.0`、发布 GitHub Release；`e69e052` 与本地镜像 `a9d83141...` 通过平台侧全量自动化、隔离演练、稳定性、SBOM/许可/新鲜扫描与本地 Cosign 验证。目标环境专属项由部署方自验 |
| 部署方生产上线 | **由部署方自验** | 部署方按自身 IdP、授权语料与账单、容量、监控值班、异地灾备、KMS/HSM、内核与签名制度验收；平台本地结果不替代部署方生产放行 |

v0.2 候选阶段的应用版本为 `0.1.0-SNAPSHOT`。v0.3 发布工程分支已将候选版本确定为 `0.3.0`，对应证据绑定代码提交 `edc62c72aa0045d81086d02cce817e4d21a36a4c` 与本地镜像摘要 `sha256:2fb79904a3e2b19ca87eaab5968d05c677fab4dd06d8af1b2a1c061de52f2202`。本报告中的 GO/NO-GO 是工程候选判断，不构成生产上线批准或开源法律意见。

## v0.3 RC1 统一候选标识

| 项目 | 值 |
|---|---|
| 候选分支 | `codex/v0.3-candidate` |
| 主线基线 | `7a07d78d9867adc56189fed0e76a6a8e49823225`，保持不变 |
| 被测代码提交 | `6ad0dda2cbac7818660fb604e23c6e4ca0552e02` |
| 候选镜像 | `ai-capability-platform:0.3.0-rc1-6ad0dda`，Linux `arm64` |
| 本地镜像 ID 与 OCI manifest digest | `sha256:034d26ddf87d5a789acea3f48d356b57388c4a412b1da1441449cb4c29dae809` |
| 宿主全量验收 JAR SHA-256 | `c25358bd6b63a8853eb128418ea347fc858ee4b1f94c195174c6bfc964b114d5` |
| 镜像内应用 JAR SHA-256 | `0d79dff810d898b813b3afd5a63933347c8f7c08bd5ead5c4eb8eba2835e07e5` |
| 数据库版本 | PostgreSQL 18.6，Flyway V1 至 V15 |
| 自动化全量验收 | 145 项通过，0 失败、0 错误、0 跳过。Python 契约测试 20 项通过 |
| 隔离演练与供应链 | 解析器、AppArmor/seccomp、真实 clamd/EICAR、SIGTERM、逻辑恢复、定时备份、PITR/pgvector、60 秒负载与故障注入、25 条规则与隔离 Alertmanager 路由、247 组件镜像 SBOM、0 HIGH/CRITICAL 扫描、Cosign 正反向验签均通过 |

详细产物、证据和未验证边界见[RC1 统一候选报告](production-readiness/rc1-candidate.md)与[verification-summary.json](production-readiness/evidence/rc1/verification-summary.json)。

## v0.2 候选标识（历史）

| 项目 | 值 |
|---|---|
| 候选分支 | `codex/v0.2-release-candidate` |
| 合并前主线基线 | `ff79d68`，历史验收对象 |
| 候选交付提交 | `a4b9db0`，已通过远端 CI 并快进合入 `main` |
| 候选代码提交 | `0f3f3192ca619b97bacb69a2d0aa0d20774e8e8c` |
| 候选镜像标签 | `ai-capability-platform-rc-image:0f3f319` |
| 候选镜像本地 ID | `sha256:fe10ba7e7b0b6aebad3553de0e3b21f2df452a9818113465621260fda1e066d9` |
| 镜像平台 | Linux `arm64`，本机构建，尚未推送注册表 |
| 应用 JAR SHA-256 | `18fe3720e7e87b84224809985e33d9a0f7692aaad224ce9400d3ae7b5de6a6f4` |
| 数据库版本 | PostgreSQL 18.6，Flyway V1 至 V13 |

候选代码提交汇集以下已验证分支：`codex/v0.2-rag`、`codex/v0.2-rag-validation`、`codex/v0.2-model-integration`、`codex/v0.2-jwt-isolation`、`codex/v0.2-runtime-access`、`codex/v0.2-file-scanning`、`codex/v0.2-parser-isolation`、`codex/v0.2-production-stability`、`codex/repository-infrastructure` 和 `codex/open-source-compliance`。本阶段只新增运维文档、告警规则、演练脚本和合规证据，不修改业务代码、数据库迁移或镜像输入。

## v0.3 数据安全分支证据

以下证据绑定 `codex/v0.3-data-security` 的加固提交 `b86e35aa2574ce99bc22f76dda4abe1e9e6370ee`，基线为 `main` 的 `7a07d78`。本分支未改动数据库迁移、`main` 或正式版本，证据提交只记录结果，不扩大代码改动范围。

| 项目 | 绑定值 |
|---|---|
| 被测加固提交 | `b86e35aa2574ce99bc22f76dda4abe1e9e6370ee` |
| 应用 JAR SHA-256 | `8d5f0ebc2a0ab1eea6498d25c00cc85ea8b81226ace7e0bac59f86cee98d224f` |
| API 演练镜像 | `ai-capability-platform-api:v03-data-security`，Linux `arm64`，`sha256:f65caa84a465405d92a7b6bdaed0c8d364354fbc00f7cdbcfa9a442c0c89d12b` |
| clamd 演练镜像 | `ai-capability-platform-clamd:local`，Linux `amd64`，`sha256:1f64277b1402d0aced0ec9a684ad2eb2b886dff2df613159bcf6e94a1e40dfbf`，默认用户 `100:10001` |
| PostgreSQL/pgvector 演练镜像 | `platform-pgvector:18.6`，Linux `arm64`，`sha256:63bf15d29edc709a26c1acedb536040c0d9ef710ee4bd37b4ab04b4e8baf82fa`，pgvector `0.8.4` |
| 全量测试 | JDK 25、Colima Docker、PostgreSQL 18.6 Testcontainers，`./mvnw -B -ntp clean verify`，78 项通过，0 失败、0 错误、0 跳过 |

实测结果：

- **定时逻辑备份。** OpenPGP AES-256 加密归档、`0600` 对象与校验/元数据边车、异地上传器逐文件核对、上传失败时保留本地对象并跳过过期清理、缺少上传器时 fail-closed、成功后按保留期清理，以及在全新 PostgreSQL 18.6 单事务恢复均通过。没有读取 `.env`，输出不含临时口令或明文归档。
- **逻辑恢复。** 207,196 字节 `pg_dump --format=custom` 归档恢复后，Flyway V1 至 V13、表所有权、文档修订、ACL、原件字节、索引代次、片段、3 条向量和检索结果保持一致；备份后的源库删除与新修订未进入恢复库。
- **WAL/PITR 与 pgvector。** `ops/backup/archive-wal.sh` 完成原子硬链接提交、`0600` 权限、幂等重试、拒绝覆盖、失败保护及异地上传器握手。真实基础备份 50,168 KiB 用时 0.38 秒，恢复提升用时 0.68 秒，归档目录 8 个文件、114,696 KiB；恢复点前标记存在，恢复点后写入被排除，pgvector `0.8.4`、HNSW 索引、近邻结果、文件哈希与 ACL 均恢复。
- **真实 clamd。** ClamAV `1.5.5`、特征库版本 `28210`（`bytecode.cvd`、`daily.cvd`、`main.cvd`）拒绝运行期构造的 EICAR；干净文件放行，停机时上传返回 503 且无部分写入，重启后恢复；日志记录检测名称而不保存原始样本；`knowledge_scan_*` 槽位与结果指标已导出。扫描容器为非 root、只读根文件系统、无网络、丢弃全部能力、禁用提权，限额 2 CPU、1536 MiB、256 PIDs 与受限 tmpfs。演练 CVD 文件时间为 2026-12-14，在 2026-12-21 运行时出现超过 7 天提示，因此特征库新鲜度和生产刷新链路仍需目标环境验收。
- **解析隔离与资源耗尽。** 自定义 seccomp 拒绝 AF_INET，真实 AppArmor 4.0.1 profile 拒绝未列入白名单的执行访问；Markdown、DOCX、PDF 正常解析；16 MiB+1 解压展开 DOCX、2049 条目 DOCX 和 1,000,001 UTF-16 文本返回 413 且无部分写入；并发突发产生 1 次成功与 7 次 `PARSER_BUSY`，槽位恢复且解析器停机/重启保持 fail-closed，API 健康保持 `UP`。临时容器、卷、网络和内核 AppArmor profile 已清理。
- **配置与规则。** `promtool check rules` 通过，规则共 18 条；标准、解析器、AppArmor 与两种 clamd Compose 组合通过 `docker compose config -q`；`shellcheck`、`bash -n`、Python 编译、Markdown 链接、敏感信息扫描与 `git diff --check` 通过。ClamAV 构建在没有显式 `CLAMAV_BASE` 时拒绝，生产必须通过受控流水线固定并刷新基础镜像摘要。

该分支证明仓库内备份、恢复、扫描和解析隔离实现可以在本地隔离环境执行，不等同于目标环境持续运行证明。独立 S3 兼容对象存储、KMS 与解密私钥托管、对象锁、跨区域复制、持续 `archive_command`、真实 RPO/RTO、云端 PostgreSQL 差异、目标内核/容器组合、更广恶意样本集、自动特征库更新链路、告警路由和最终候选重新验收仍是放行前工作。

## 集中验证证据

### 全量构建与测试

在被测代码 `0f3f319` 上使用 JDK 25、Colima Docker 和 PostgreSQL 18.6 Testcontainers 运行 `./mvnw -B -ntp clean verify`。

| 项目 | 结果 |
|---|---|
| 总测试数 | 78 |
| 结果 | 0 失败，0 错误，0 跳过 |
| 测试组成 | 48 项 PostgreSQL 集成测试与 30 项单元与专项测试 |
| 失败项 | 无 |
| 覆盖重点 | 多应用隔离、预算与幂等、租约与恢复、审批重启、知识 ACL 与撤权、解析隔离、JWT 校验、Worker 停机、审批恢复和文件上传 |

测试覆盖 V1 至 V13 空库迁移与 V10 存量库升级。`codex/v0.2-rag-validation` 的既有证据还覆盖双应用、多代次数据升级、普通 PostgreSQL 与 pgvector 路径。旧分支结果只用于对应提交，不覆盖本候选的新改动。

### 隔离解析服务

在候选镜像上执行 `python3 dev/check-parser.py ai-capability-platform-rc-image:0f3f319`。

验证通过内容：

- 损坏 PDF 返回 422，不写入知识索引。
- 停止解析器容器后上传返回 503，API 健康检查保持可用且知识文档为空。
- 重启解析器后可上传 Markdown 并检索到原文。
- 临时容器、网络、卷和端口均已清理。

该证据证明 Compose 参考编排下的进程与容器边界。真实恶意文件、病毒库、seccomp、AppArmor 与目标容量仍未验收。

### 真实 SIGTERM 停机

在候选镜像上执行 `python3 dev/check-graceful-shutdown.py ai-capability-platform-rc-image:0f3f319 python:3.12-slim`，使用位于 Worker 网络命名空间内的合成 Ollama 兼容延迟模型。

实测结果：

- 在途 Run 收到真实 `SIGTERM` 后在 15.2 秒完成，退出码为 `143`，属于正常 JVM 信号退出，不是强制终止的 `137`。
- 停机排空期间租约到期时间继续前移，原 Worker 完成写入。
- 第二个排队 Run 在停机期间保持 `QUEUED` 与 `READY`，0 次尝试。
- 重启后的新 Worker 获取排队任务并只执行一次，两项任务均只有一次成功尝试。
- 测试后无残留容器、网络或卷。

本次覆盖普通 Run 的 Worker 排空与重启接管，没有覆盖工作流、评测和真实模型调用在停机窗口内的行为。

### 备份恢复演练

在候选镜像上执行 `python3 dev/check-backup-restore.py --image ai-capability-platform-rc-image:0f3f319`。

实测结果：

- 使用真实 `pg_dump --format=custom` 生成约 207 KB（207201 字节）归档，包含 V1 至 V13 历史和 3 条向量。
- 源库随后删除文档并生成新修订，证明备份时点状态与源库现状可区分。
- 全新 PostgreSQL 18.6 实例通过单事务 `pg_restore` 恢复成功。
- 恢复后的 Flyway 历史、表所有权、文档修订、ACL、文件对象 SHA-256、索引代次、片段和向量数量与备份时点一致。
- 恢复后的 API 可读取原件字节、执行检索与权限抽检，受限文档没有泄露到搜索。
- 临时容器、网络、卷和随机数据库口令均被清理，没有读取本机 `.env` 或真实凭据。

本次没有验证 WAL 归档、时间点恢复、异地备份、百万级数据规模、pgvector HNSW 索引重建耗时或持续 RPO/RTO。

### 监控与告警

- 在候选代码上启动隔离 API 并抓取真实 `/actuator/prometheus` 输出，核对 HTTP、HikariCP、JVM、磁盘和解析隔离指标。
- 实测解析成功产生 `knowledge_parser_duration_seconds_count{result="success"}`；并发 6 次上传、解析并发为 1 时，1 次成功、5 次返回 503，并产生 `knowledge_parser_rejected_total` 5.0。
- Prometheus `promtool check rules` 校验 `ops/prometheus/alerts.yml` 通过，共 14 条规则。
- 监控文档明确记录：Worker 在 Compose 中不监听 HTTP，当前没有队列与租约自定义指标，需由数据库只读聚合和容器状态补充。

告警规则与监控平台路由尚未接入目标环境，阈值仍待目标负载校准。

### 开源合规与镜像证明

| 范围 | 结果 |
|---|---|
| Maven 依赖 | 190 个组件，18 直接、172 传递，compile 139、runtime 9、test 42 |
| Maven SBOM | CycloneDX 1.6，`./scripts/generate-compliance.sh --check` 逐字节一致 |
| 运行镜像 | CycloneDX 1.7，257 个组件 |
| 镜像组件分类 | 106 个 Ubuntu 包、1 个 Eclipse Temurin JRE、137 个 Maven 运行制品、1 个 Pebble、11 个 Go 模块、1 个发行版标识 |
| 许可证状态 | 244 个已声明，12 个未知，1 个不适用 |
| 镜像复现 | `./scripts/generate-image-sbom.sh --check` 对两个镜像产物逐字节一致 |
| 人工校正 | 2 个内嵌 POM 元数据误识别、1 个 Okio 版本误标、26 个 Maven 许可证补充、3 个同源码 OS 包补充、3 个 Debian 版权人工校正、1 个 Java 运行时声明 |
| 保留差异 | 3 项 Trivy 与 Maven 清单的许可证表述差异，未静默覆盖 |

12 个未知项为 Pebble 二进制与 11 个内嵌 Go 模块。对外分发前需完成上游许可证复核或更换基础镜像。漏洞库停留在 2026-11-10，且本次镜像扫描只执行许可证与成分发现，没有完成新鲜漏洞扫描、镜像签名或注册表发布证明。

### 配置与回滚兼容性

- 使用一次性随机口令验证 `compose.yaml`、`compose.parser.yaml` 与 `compose.clamd.yaml` 组合能通过 `docker compose config -q`。
- 在隔离 PostgreSQL 18.6 上，候选程序先将空库迁移至 V13，随后 `ff79d68` 主线旧程序连接同一数据库启动成功，健康检查返回 `UP`，数据库保持 V13。
- 该实验证明增量表结构允许旧二进制启动，不证明旧程序尊重 V11 的 `readers` ACL、V12 文件对象或后续安全修复。生产回滚边界见[发布与回滚手册](operations/release-and-rollback.md)。

## 真实模型与 IdP 边界

### 模型

- 已使用合成输入完成 DeepSeek V4 Flash 与本地 Ollama `qwen3.5:9b-mlx` 的生成与结构化提取联调，字段证据与 token 用量返回正常。
- 本地 `embeddinggemma-2:740m` 已验证检索、引用区间和撤权后拒答；pgvector 0.8.4 与数组精确检索路径均有集成测试。
- 真实模型密钥仅通过运行时秘密注入，本候选文档、代码、测试和产物不包含凭据。费用未与供应商账单核对，真实模型质量、速率限制、失败降级、数据外发合规和目标产品标注集验收均未完成。

### IdP

- 当前没有提供目标 IdP 的发行方、受众、令牌声明映射、密钥轮换周期和撤销机制。
- 临时 OIDC 集成测试覆盖签名、受众、过期时间、租户与应用停用、公钥轮换、审批和权限隔离。
- v0.3 身份与权限分支 `codex/v0.3-idp-access` 已补充本地追加式个人访问决定、`platform.access.manage` 管理接口、SSE 撤权断流，以及 Run、工作流和评测 Worker 在外部调用前的个人权限复核。代码提交 `46496cc` 在 JDK 25 与隔离 PostgreSQL 18.6 上通过 84 项全量测试，其中身份与权限专项 15 项。详细证据与目标环境清单见[身份、权限与在线撤权](production-readiness/identity-access.md)。
- Worker 不保存用户令牌，现在使用任务创建时间与提交主体复核本地个人决定表。目标 IdP 的 SCIM/Webhook 或事件同步连接器、密钥缓存与旧密钥失效时延、时钟同步、真实撤权传播及生产令牌生命周期尚未验收，P1 仍保持打开。

## 正式生产发布阻断项

以下项目关闭前，生产发布结论保持 **NO-GO**。

| 编号 | 阻断项 | 当前缺口 | 关闭证据 |
|---|---|---|---|
| P1 | 真实 IdP 与权限传播 | 统一候选已含本地个人撤权、V15 强制 RLS、SSE 断流和每次模型派发前 Worker 复核，并通过 145 项全量验收。目标 IdP 声明映射、密钥轮换、租户与应用停用、撤销事件同步及传播时延未实测 | 目标 IdP 集成报告与只读探针输出，覆盖跨租户、应用、主体、审批人、令牌过期、密钥轮换和撤权传播。工具见 [target-verification.md](production-readiness/target-verification.md) |
| P2 | 真实模型质量、费用与降级 | 统一候选已通过逐项费率、备用预算、429/超时/fallback、费用一致性与评测工具测试。缺少授权目标标注语料、DeepSeek 与本地 Ollama 真实对照、真实账单逐笔对账和目标限流验收 | 批准模型清单、经授权语料哈希、双模型报告、供应商费用对账、数据外发评审、目标标注集指标与限流降级实测 |
| P3 | 目标环境容量与稳定性 | 统一候选已完成本地 60 秒混合负载与幂等、模型、解析器、连接池、数据库、SIGKILL 接管演练。未执行目标生产规格、多档并发、长稳与容量拐点测量 | 记录目标硬件、并发、吞吐、P50/P95/P99、错误率、连接池、解析槽位、队列积压、资源和恢复时间的容量报告。本地基线见 [stability.md](production-readiness/evidence/rc1/stability/stability.md) |
| P4 | 生产监控接入 | 统一候选已有 V14 队列、租约与心跳指标，25 条规则通过校验，隔离 Alertmanager 实收 critical 与 warning 路由。未接入目标监控平台与真实值班渠道 | 目标 Prometheus 抓取、规则加载、去重静默升级、告警触发到值班响应和阈值校准记录 |
| P5 | 生产备份与灾备 | 统一候选完成加密定时备份、异地上传器握手、逻辑恢复、WAL/PITR、pgvector、文件哈希与 ACL 及 V15 撤权恢复。目标持续归档、真实对象存储、KMS/HSM、对象锁与批准 RPO/RTO 未验收 | 目标存储、密钥托管、不可变保留、持续归档与定期 PITR 记录，以及批准的 RPO/RTO 和切换演练 |
| P6 | 恶意文件与隔离边界 | 统一候选通过真实 ClamAV 1.5.5/28218 与 EICAR、特征库时效门槛、seccomp、AppArmor 4.0.1、压缩炸弹与资源耗尽演练。目标内核组合、长期刷新链路、更广样本集和目标容量未验收 | 目标运行时安全测试报告，覆盖批准样本集、解析器逃逸、资源耗尽、特征库刷新失败保护、漏洞响应和目标容量 |
| P7 | 生产配置失败保护 | API 与 Worker 已实现严格启动失败保护并通过回归，五种 Compose 配置渲染通过，clamd 特征库时效变量传递已修正。目标部署清单与目标秘密注入尚未实测 | 目标预发布环境弱配置拒绝启动记录、完整配置审计与秘密注入验证，不记录秘密值 |
| P8 | 供应链与发布制品 | 统一候选已绑定 `6ad0dda` 与镜像 `034d26dd...`：版本 `0.3.0`，247 组件、0 未知许可证，新鲜扫描 0 HIGH/CRITICAL、43 MEDIUM、5 LOW 无上游修复，回环注册表摘要与 Cosign 正反向验签通过。生产注册表、KMS/HSM 正式签名、透明日志策略、残留风险接受和发布授权未完成 | 经授权确定生产注册表与不可变保留，使用正式密钥和透明日志或批准策略签名验签，安全负责人书面接受残留漏洞，并对冻结候选与新摘要重跑全量验证 |

## 明确的非本次发布范围

以下内容在架构中属于后续阶段，不构成本候选的隐性承诺：独立 S3 兼容对象存储、异步解析队列、OCR、历史文件重扫、生成式问答、外部审批凭据核验、写入工具、分支与并行工作流、受限智能体、通知投递 Worker、应用管理界面、正式 OpenAPI 描述、事件与幂等清理任务、自动灰度和真实模型质量校准。

## 转为生产 GO 的条件

1. 关闭 P1 至 P8，并由平台负责人、安全负责人、SRE 与数据责任方书面确认。
2. 对确定的正式版本和最终镜像摘要重新执行全量 `clean verify`、Maven 与镜像合规检查、解析隔离、真实 `SIGTERM`、加密备份、WAL/PITR、真实 clamd 与文件隔离演练。
3. 在目标环境完成 IdP、模型、监控、容量、灾备和恶意文件验收，保存与分析本次隔离环境证据不同的真实测量记录。
4. 记录发布提交、镜像摘要、SBOM、变更单、回滚目标、备份标识和批准人，按[发布与回滚手册](operations/release-and-rollback.md)执行发布。

## 相关资料

- [监控、指标与告警](operations/monitoring.md)
- [发布与回滚手册](operations/release-and-rollback.md)
- [备份与恢复手册](operations/backup-restore.md)
- [备份、WAL/PITR 与异地保存说明](../ops/backup/README.md)
- [文件扫描与解析隔离说明](../ops/security/README.md)
- [开源合规与依赖证明](compliance/README.md)
- [镜像级 SBOM 与许可证清单](compliance/images/README.md)
- [发布工程与供应链准入证据](production-readiness/release-engineering.md)
- [工程进度与下一步](progress.md)
