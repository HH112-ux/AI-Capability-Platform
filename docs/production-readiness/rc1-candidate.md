# v0.3 RC1 统一候选与生产预准入报告

本文汇总 `codex/v0.3-candidate` 在 `main` 基线 `7a07d78` 上集成五条 v0.3 工作流后的 RC1 工程验收结果。结论分为两层。受控内部联调与候选工程验收 **GO**，正式生产发布保持 **NO-GO**。P1 至 P8 中依赖目标环境、正式供应链信任根和明确发布授权的项目仍未关闭。

## 候选标识

| 项目 | 值 |
|---|---|
| 候选分支 | `codex/v0.3-candidate` |
| 主线基线 | `7a07d78d9867adc56189fed0e76a6a8e49823225`，保持不变 |
| 被测代码提交 | `6ad0dda2cbac7818660fb604e23c6e4ca0552e02` |
| 应用版本 | `0.3.0`，未创建正式发布标签 |
| 宿主全量验收 JAR SHA-256 | `c25358bd6b63a8853eb128418ea347fc858ee4b1f94c195174c6bfc964b114d5` |
| OCI 镜像引用 | `ai-capability-platform:0.3.0-rc1-6ad0dda` |
| OCI 镜像 ID 与单平台 manifest digest | `sha256:034d26ddf87d5a789acea3f48d356b57388c4a412b1da1441449cb4c29dae809` |
| 镜像 OCI revision | `6ad0dda2cbac7818660fb604e23c6e4ca0552e02` |
| 镜像内应用 JAR SHA-256 | `0d79dff810d898b813b3afd5a63933347c8f7c08bd5ead5c4eb8eba2835e07e5` |
| 架构与系统 | Linux `arm64`，Ubuntu 24.04，Eclipse Temurin JRE 25 |
| 数据库版本 | PostgreSQL 18.6，Flyway V1 至 V15 |
| 远端 CI | GitHub Actions `CI` run `50957404730` 在证据提交 `84b2f7a` 上通过，耗时 1 分 29 秒，包含全量 `clean verify` 与许可证/SBOM 一致性检查 |
| 统一机器可读摘要 | [verification-summary.json](evidence/rc1/verification-summary.json) |
| 演练摘要 | [drills.md](evidence/rc1/drills.md) |

宿主机 JAR 与镜像内 JAR 的 513 个压缩条目在顺序、解压内容、CRC、大小、时间戳和权限上完全一致。归档字节差异来自宿主机 JDK 25.0.2 与镜像构建 JDK 25.0.4.1 的 ZIP 扩展字段输出，不代表代码或依赖不同。发布与审计同时绑定两个 SHA-256 和 OCI 摘要。

## 第一阶段：集成缺陷清零

| 缺陷或风险 | 修复与回归证据 | 状态 |
|---|---|---|
| 超时配置构造器与生产校验冲突 | `ModelProperties` 对非正连接与请求超时直接拒绝，生产配置校验保留启动失败保护，专项与全量通过 | 已关闭 |
| 重试、退避与 fallback 前撤权窗口 | 每次获得模型并发槽后重新检查租约、取消、个人访问决定与文档可见性，已发出请求允许迟到回执结算一次 | 已关闭，目标 IdP 传播仍列 P1 |
| 云端逐项费率、备用预算与费用一致性 | 所有云端允许模型均要求正输入和正输出费率，预留覆盖主模型全部尝试及不同备用模型一次调用，提交回执与实际模型同事务保存 | 已关闭 |
| API 与 Worker Compose 参数不一致 | 补齐重试、退避、备用模型、允许模型、并发、超时、费率和运行并发。发现并修复 clamd 特征库时效环境变量拼写错误，五种组合渲染通过 | 已关闭 |
| V14、V15 迁移与回滚兼容 | V10 存量双应用多代次升级至 V15，V15 注入索引冲突时事务回滚到 V14，V14 聚合函数仍可用，去除冲突后可升级。逻辑恢复验证恢复库 V15 撤权返回 403 | 已在隔离 PostgreSQL 关闭，目标规模锁耗时仍待测量 |
| 停机演练租约配置绑定 | 修正为标准 `PLATFORM_RUNTIME_LEASE_DURATION` 与 `PLATFORM_RUNTIME_LEASE_RENEW_INTERVAL`，真实 SIGTERM 演练确认 Worker 采用 6 秒短租约并持续续期 | 已关闭 |

在 `6ad0dda` 上执行 `./mvnw -B -ntp clean verify`，共 145 项测试通过，0 失败、0 错误、0 跳过。Python 契约测试 20 项通过。全量测试包含 V1 至 V15 迁移、权限隔离、撤权与恢复、模型重试与计费、生产配置失败保护、Worker 心跳与聚合指标、文件扫描、解析隔离、备份与 PITR 等路径。
证据提交 `84b2f7a` 推送后，GitHub Actions `CI` 在远端 Ubuntu 环境完成全量 `clean verify` 与许可证/SBOM 检查并通过。远端运行存在两项非阻塞工具链维护提示，`actions/checkout@v4` 与 `actions/setup-java@v4` 正在 Node.js 24 强制运行并提示 Node.js 20 弃用，`setup-java v4` 另有弃用提示，不影响本次验收结果。

## 第二阶段：容量、稳定性与告警

在统一候选镜像上完成 60 秒、4 个 Run 客户端的混合合成负载，另有上传、目录、检索与引用问答流。结果见 [stability.md](evidence/rc1/stability/stability.md) 与 [stability.json](evidence/rc1/stability/stability.json)。

| 指标 | 本地实测 | 说明 |
|---|---:|---|
| Run 受理 | 1077 次，0 错误，P95 28.363 ms | 含回环网络，不是生产分位数 |
| Run 完成闭环 | 1077 次，0 错误，P95 244.364 ms | 合成模型与离线向量 |
| 调度延迟 | P95 60.497 ms | 数据库就绪到首次领取 |
| 上传 | 397 次，0 错误，P95 465.416 ms | 隔离解析容器 |
| 搜索与引用问答 | 各 532 次，0 错误，P95 26.036 ms 与 33.449 ms | 合成索引数据 |
| 租约接管 | 17.528 ms | SIGKILL 后 6 秒租约到期，幸存 Worker 接管 PREPARED 任务 |
| 资源 | API CPU 最大 39.83%，Worker 各最大约 15%，PostgreSQL CPU 最大 35.32% | Colima 2 CPU 虚拟机采样 |

故障注入全部通过：

- 六个同幂等键并发请求只生成一个 Run、一次供应商调用、一次预留和一次结算，同键改输入返回 409。
- 模型先返回 429 并遵守 `Retry-After`，再超时，fallback 成功一次，后续主模型恢复成功。用量标记降级和估算。
- 解析器停机时上传返回 503 且无部分写入，重启后检索恢复。
- 个人访问决定表加锁导致 API 连接池占满和超时，解锁后恢复。
- 数据库中断时 `platform_work_metrics_up` 从 1 变 0，恢复后转回 1，Worker 与后续 Run 恢复。
- 暂停 Worker 后对持有 PREPARED 与 SUBMITTED 的实例发送 SIGKILL。幸存者只接管未提交任务，已发出调用保持 `EXTERNAL_OUTCOME_UNKNOWN` 并只对账一次。

Prometheus `2.55.1` 校验 25 条告警规则成功。隔离 Alertmanager `0.27.0` 实际接收并路由数据库连接超时告警到 `/critical`、解析拒绝告警到 `/warning`，未向任何真实值班渠道发送消息。本地结果仅证明驱动、规则和路由链可用，目标容量、长稳、阈值校准和值班触发仍阻止 P3 与 P4 关闭。

## 第三阶段：安全、文件与灾备复验

- **解析隔离与内核限制。** 统一候选镜像保持非 root、只读根文件系统、丢弃全部能力、禁用提权、无网络、2 CPU、1024 MiB、128 PIDs 与受限 tmpfs。自定义 seccomp 拒绝 AF_INET，内核 AppArmor 4.0.1 拒绝白名单外执行。Markdown、DOCX、PDF 可解析，16 MiB+1 展开 DOCX、2049 条目 DOCX 与 1,000,001 UTF-16 字符文本返回 413 且无部分写入。并发突发产生 1 次成功与 7 次 `PARSER_BUSY`，无槽位泄漏。演练后已卸载临时 profile。
- **真实 clamd 与特征库时效。** ClamAV 1.5.5、特征库版本 28218、日库构建时间 `2026-12-21T06:25:47Z`，演练时年龄 72726 秒，低于默认 72 小时门槛。真实 EICAR 被拒绝，干净上传、停机 503、无部分写入、恢复与扫描指标均通过。在统一候选镜像上复用日库版本 28210 的过期扫描镜像进行负向复验，日库年龄 764928 秒，干净上传仍返回 503 `FILE_SCAN_UNAVAILABLE`，文档、文件对象与片段计数均为 0，并导出过期拒绝计数。断网且不缓存重跑 `ops/security/clamd/refresh.Dockerfile` 时，`freshclam` 在更新阶段以退出码 11 失败，未生成失败标签，现有扫描镜像和统一候选镜像摘要均未变化。Compose 和 Spring 配置绑定新增回归测试，保证 `PLATFORM_KNOWLEDGE_SCAN_MAXIMUM_SIGNATURE_AGE` 能传入 API 与 Worker。
- **逻辑备份与权限恢复。** 222287 字节自定义归档在全新 PostgreSQL 18.6 恢复，Flyway V1 至 V15、表所有权、ACL、文档、文件 SHA-256、索引代次、片段与 3 条向量一致。备份后源库变更未进入恢复库。V15 恢复库撤权返回 403，源库后续恢复授权返回 200，证明恢复不会丢弃撤权。审计、RLS 与运行角色授权一致。
- **定时备份与异地移交握手。** OpenPGP AES-256 加密、异地上传器逐文件回执、上传失败保留本地对象并跳过清理、成功移交后才清理过期对象、新库解密恢复均通过。
- **WAL/PITR 与 pgvector。** `archive-wal.sh` 原子提交、幂等重试、拒绝覆盖与缺失异地上传器时失败保护通过。基础备份 50284 KiB 用时 0.34 秒，恢复提升 0.68 秒，8 个 WAL 文件共 114696 KiB。恢复点前 V15 撤权与 V14 聚合保留，恢复点后写入被排除，pgvector 0.8.4、HNSW、近邻排序、文件字节与哈希、ACL 恢复一致。

上述证据覆盖本地隔离环境，目标异地存储、KMS/HSM、对象锁、持续 WAL 归档、批准 RPO/RTO、目标内核组合、持续特征库刷新与扩大恶意样本集仍未验收。

## 第四阶段：模型与身份准入工具

仓库内工具和隔离验证已完成，目标输入尚未提供：

- `dev/check-model-readiness.py` 支持经批准的 JSON/JSONL 标注语料，计算检索 Recall@K、MRR、问答引用准确率、拒答、结构化字段依据、延迟、用量与逐笔账单对账。令牌文件需为私有普通文件，仅允许 HTTPS 或数字回环 HTTP，禁止重定向。云端模型零费率不能绕过逐项校验。
- `dev/compare_model_reports.py` 强制 DeepSeek 与本地 Ollama 使用相同语料、覆盖分母、索引代次、门槛和完整对账，并拒绝将不同来源报告拼接为目标证据。
- `dev/check_target_access.py` 定义目标 IdP 的 valid、wrong-audience、missing-claims、expired、wrong-app、new-key、retired-key、disabled-app、disabled-tenant、revoked、revoked-reviewer、old-after-restore、renewed 与 reviewer 只读探针。探针只输出状态和耗时，不读取或回显令牌与响应。
- [target-verification.md](target-verification.md) 给出目标环境实测记录模板。仓库内不含目标 IdP 参数、经授权标注语料、真实账单或目标部署凭据。

当前未执行真实目标 IdP 联调、经授权的 DeepSeek 与本地 Ollama 对照评测、真实供应商账单核对、真实限流与费用对账。pytest 与合成模型演练不能替代这些证据，P1 与 P2 保持打开。

## 第五阶段：统一供应链与发布证据

### 合规与漏洞

| 项目 | 当前统一候选结果 | 证据 |
|---|---|---|
| Maven 组件 | 190 个，直接 18，传递 172，12 个复核项，3 组嵌入审计，可复现 | [Maven SBOM](../compliance/sbom.cdx.json)、[依赖许可证清单](../compliance/dependency-licenses.json)、[第三方声明](../../THIRD_PARTY_NOTICES.md) |
| 镜像 SBOM | 247 个组件，246 个已声明，0 个未知，1 个不适用，135 个内嵌 Maven JAR 哈希一致 | [镜像 SBOM](../compliance/images/sbom.cdx.json)、[镜像许可证清单](../compliance/images/image-licenses.json) |
| 新鲜漏洞扫描 | Trivy 0.76.2，漏洞库更新于 `2026-12-22T01:12:17Z`，生成于 `2026-12-22T02:44:43Z`。0 CRITICAL、0 HIGH、43 MEDIUM、5 LOW，可修复 0，门禁 PASS | [vulnerabilities.json](../compliance/images/vulnerabilities.json) |
| 本地摘要与签名 | 回环注册表推送后 manifest digest 与本地镜像 ID 一致，Cosign v3.1.7 正向验签退出 0，错误公钥退出 1，OCI subject 与 bundle 摘要一致 | [signature.json](evidence/rc1/signature/signature.json)、[rc1-signature.md](rc1-signature.md) |

漏洞扫描中余下的 48 项均为 Ubuntu 24.04 当前仓库无修复版本的 `affected` 项，不能表述为镜像无已知漏洞。签名使用一次性本地验证密钥，并设置 `rekorThreshold=0` 与 `timestampThreshold=0`。正式注册表不可变保留、生产 KMS/HSM 签名信任根、透明日志或经批准的离线签名策略、残留 MEDIUM/LOW 书面风险接受均尚未完成。

### P1 至 P8 统一准入矩阵

负责人栏在用户未提供具名人员时保留责任角色，不虚构姓名。代码、镜像和报告均绑定统一被测提交 `6ad0dda2cbac7818660fb604e23c6e4ca0552e02` 与本地镜像 `sha256:034d26ddf87d5a789acea3f48d356b57388c4a412b1da1441449cb4c29dae809`。

| 编号 | 工作项 | 负责人 | 已验证范围与证据 | 风险与未验证范围 | 评审结论 |
|---|---|---|---|---|---|
| P1 | 身份与权限 | 平台身份负责人、安全负责人待指定 | 个人访问决定、V15 RLS、JWT 与撤权专项及全量 145 项通过，Worker 在重试/备用调用前复核，V15 逻辑与 PITR 恢复验证。证据见 [identity-access.md](identity-access.md) | 真实目标 IdP 声明映射、受众、公钥轮换、租户与应用停用、个人撤权事件同步及时延、审批隔离和目标时钟未实测 | **NO-GO**，目标环境阻断 |
| P2 | 模型质量与成本 | 模型负责人、数据责任方待指定 | 逐项费率、备用预算、费用一致性、429/超时/fallback 与 usage 标记通过。评测与账单工具、全套 20 项 Python 契约测试通过。证据见 [model-quality.md](model-quality.md) | 授权目标标注语料、DeepSeek 与本地 Ollama 真实对照、引用准确率、拒答、字段依据、真实账单逐笔对账、目标限流与数据外发许可未完成 | **NO-GO**，目标环境阻断 |
| P3 | 目标环境容量与稳定性 | SRE、平台负责人待指定 | 60 秒、4 客户端混合负载零错误，受理 P95 28.363 ms，调度 P95 60.497 ms，接管 17.528 ms，全部故障注入通过，资源已清理。见 [stability.md](evidence/rc1/stability/stability.md) | 仅本地合成负载。生产规格、多档并发、长稳、数据库与网络真实故障、SSE 分位数、队列拐点和容量余量未测 | **NO-GO**，本地基线通过，生产容量未验证 |
| P4 | 监控与告警路由 | SRE、值班负责人待指定 | V14 队列、租约与心跳指标，25 条规则通过 Prometheus 2.55.1 校验，隔离 Alertmanager 0.27.0 实收 critical 与 warning 两种路由 | 目标 Prometheus/Alertmanager、真实值班渠道、去重静默升级、阈值校准、告警响应 SLO 未演练 | **NO-GO**，隔离路由通过，目标接入阻断 |
| P5 | 灾备与备份 | 数据平台负责人、安全负责人待指定 | 加密定时备份、异地上传器握手、逻辑恢复、WAL/PITR、pgvector HNSW、文件哈希、ACL 与 V15 撤权恢复通过。见 [backup-restore.md](../operations/backup-restore.md) | 真实异地对象存储、KMS/HSM、对象锁、跨区域复制、持续归档、目标 RPO/RTO 与百万级恢复耗时未验收 | **NO-GO**，本地恢复通过，目标灾备未验证 |
| P6 | 文件安全与隔离 | 安全负责人、平台负责人待指定 | 真实 clamd 1.5.5/28218、EICAR、特征库 72 小时门槛与过期阻断、断网刷新失败保护、seccomp、AppArmor 4.0.1、压缩炸弹与资源耗尽、解析器停机与槽位恢复通过 | 目标内核与容器运行时、更多恶意样本、目标环境长期特征库刷新调度与回滚、目标容量与漏洞响应链未验收 | **NO-GO**，本地隔离通过，目标环境阻断 |
| P7 | 生产配置失败保护 | 平台负责人、发布负责人待指定 | API 与 Worker 启动阶段拒绝 development、stub、缺密钥、弱端点、零费率、通配符等配置。五种 Compose 组合通过，发现并修复 clamd 特征库时效变量拼写错误，新增环境绑定回归 | 目标部署清单、秘密注入、弱配置拒绝启动记录、目标网络与数据库参数尚未实测 | **NO-GO**，仓库加固通过，目标配置未验收 |
| P8 | 供应链与发布制品 | 发布负责人、安全负责人待指定 | 版本 0.3.0，统一提交和镜像摘要，JAR SHA-256，Maven/镜像 SBOM 可复现，0 未知许可证，新鲜扫描 0 HIGH/CRITICAL，回环摘要推送、Cosign 正反向验签通过。见 [release-engineering.md](release-engineering.md) | 生产注册表与不可变保留、KMS/HSM 正式签名、透明日志策略、48 项无修复残留风险书面接受、正式标签与发布授权未完成 | **NO-GO**，候选制品可审计，正式发布阻断 |

## 可部署、可回滚与审计边界

统一候选镜像可以作为受控内部联调与预验收制品部署到隔离环境。发布和测试应始终引用镜像摘要 `sha256:034d26ddf87d5a789acea3f48d356b57388c4a412b1da1441449cb4c29dae809`，不使用浮动标签作为回滚依据。

数据库迁移只向前执行。V15 成功后必须保留个人访问决定、审计与强制 RLS，不得直接回退到 `7a07d78` 或更早主线制品恢复业务流量。旧版不识别 V15 撤权与 V14 心跳。需要回退时必须先关闭入口、排空 Worker、核对 V15 恢复后撤权仍然有效，并按[发布与回滚手册](../operations/release-and-rollback.md)执行前向修复或经批准的数据恢复。

## 放行条件与下一步

1. 保持 `main` 为 `7a07d78`。未获得明确授权前不合并候选、不创建正式发布标签、不发布生产版本。
2. 取得目标 IdP 参数、测试身份与撤权事件通道后，完成 P1 的只读探针、审批隔离和撤权传播时延验收。
3. 提供经批准的标注语料、数据外发许可和供应商账单后，使用 `6ad0dda` 构建的统一候选镜像完成 P2 的 DeepSeek 与本地 Ollama 对照评测和逐笔费用对账。
4. 提供目标数据库、计算规格、监控与灾备参数后，执行 P3 至 P6 的目标容量、长稳、值班路由、异地恢复和内核隔离验收。
5. 由发布负责人指定生产注册表、不可变保留、KMS/HSM 签名与透明日志策略，安全负责人书面处置残留 MEDIUM/LOW 漏洞，并指定 P1 至 P8 具名负责人。
6. 冻结最终候选提交，重新执行全量 `clean verify`、Python 契约、全部隔离演练、SBOM、漏洞扫描与正式签名验签，更新 P1 至 P8 证据包。
7. 仅在全部证据有效、负责人评审通过并获得用户明确发布授权后，才允许合并主线、创建正式标签与执行正式发布。
