# v0.3 RC2 开源发布候选与部署自验说明

本文汇总 `codex/v0.3-rc2-integration` 在 RC1 基线 `codex/v0.3-candidate`（`37878e4`）上集成 RC2 四条工作流后的平台侧验收结果。本项目是**开源通用 AI 能力平台**：平台方负责通用代码、安全默认配置、部署模板、预检工具、自动化测试、供应链清单与本地隔离演练；目标 IdP、授权语料与真实账单、目标容量与监控值班、异地存储与 KMS/HSM、目标内核与部署参数等属于部署方在自身环境中的验收责任，不阻断开源平台发布候选。

结论：平台侧 RC2 开源发布候选 **GO**，并已作为 **v0.3.0** 于 2026-12-22 正式发布（合并 `main`、创建 `v0.3.0` 标签并发布 GitHub Release）。本次发布为开源源码与 GitHub Release；被验证的应用代码仍为 `e69e052`，正式发布提交仅更新发布文档、演练脚本与验证记录，未推送官方容器镜像，也未执行正式 KMS/HSM 或 Sigstore keyless 签名。P1 至 P8 中的目标环境实测不由平台方伪造或代替，部署方按自身合规要求完成。

## v0.3.0 发布状态

- `v0.2.0` 已于 2026-12-22 补发历史基线版本（tag `v0.2.0`，发布提交 `17426538dd45df85d76a5d3b911d1691995c12ad`），代码对应已验证的 v0.2 应用提交 `0f3f319`。
- `v0.3.0` 基于 `codex/v0.3-rc2-integration` 合入 `main`，使用带注释标签 `v0.3.0` 并发布 GitHub Release。正式发布提交没有修改 `pom.xml`、`src/main` 或 `Dockerfile`，代码与集成候选 `e69e052` 一致。
- GitHub Release 提供源码归档、最终构建 JAR（`ai-capability-platform-0.3.0.jar`）、SBOM、许可证清单与漏洞扫描报告；未发布官方容器镜像，部署方可按自身注册表与签名策略构建并签名。

## 候选标识

| 项目 | 值 |
|---|---|
| 候选分支 | `codex/v0.3-rc2-integration`，已合入 `main` |
| 主线基线 | `7a07d78d9867adc56189fed0e76a6a8e49823225`（v0.2.0 合并基线） |
| RC1 基线 | `codex/v0.3-candidate` @ `37878e4ef2be34b92ac26e1a5919664c7d39f0fc` |
| 被测应用代码提交（镜像构建） | `e69e052df24dd71ab69b1772ff5bf20c92c6031a` |
| 演练与门禁脚本修复提交 | `d883e75`（动态迁移版本断言）、`b914717`（V16 恢复演练覆盖；均不改变应用制品） |
| 应用版本 | `0.3.0`，已创建正式发布标签 `v0.3.0` |
| 宿主全量验收 JAR SHA-256 | `37a747855c415d7dec91fc4182a3e4b8e6131b0fba640022ee09736586511c09` |
| OCI 本地镜像引用 | `ai-capability-platform:0.3.0-rc2-e69e052` |
| 本地镜像 ID 与单平台 manifest digest | `sha256:a9d83141b97e8b067679079540fb5ab305979e1a6676830f2ddf7195492d1708` |
| 镜像 OCI revision | `e69e052df24dd71ab69b1772ff5bf20c92c6031a` |
| 镜像内应用 JAR SHA-256 | `ee6bc2bcbda5d8764ad737216493ccc40840f338cc66d3e3f5cacca001399b09` |
| 架构与系统 | Linux `arm64`，Ubuntu 24.04，Eclipse Temurin JRE 25 |
| 数据库迁移 | Flyway V1 至 V16（新增 `V16__idp_revocation_event_sync.sql`） |
| 远端 CI | GitHub Actions `CI` run `50968356848`（`26e3d1c`）、run `50968826010`（`6fc3856`）、run `50972551783`（`539d904`）与 run `50973542520`（`b914717`）在远端通过全量 `clean verify` 与许可证/SBOM 一致性检查；首轮 job 耗时 1 分 28 秒 |
| 准入结论 | 平台侧开源发布候选 **GO**；`v0.3.0` 已发布；目标环境实测属部署方自验 |

宿主 JAR 与镜像内 JAR 的 521 个归档条目在顺序、解压内容、CRC 与大小上一致；归档字节差异来自宿主与镜像构建 JDK 版本的 ZIP 输出，不代表代码或依赖不同。发布与审计需同时绑定两个 JAR SHA-256、提交与 OCI 摘要。

## 集成分支与提交

| 工作流 | 分支 | 分支 HEAD | 主要内容 |
|---|---|---|---|
| 身份撤权同步 | `codex/v0.3-idp-sync` | `ed630e85d1331db96ccc1157bdc1d05fc0b35355` | 签名 Webhook 撤权连接器、V16 追加迁移、幂等/乱序/重放/审计与 JWT/SSE/Worker 专项回归，见 [idp-sync.md](idp-sync.md) |
| 可观测性与长稳 | `codex/v0.3-soak-ops` | `462ba82457bdaff337a4a0861abf52ec8ef5b7ff` | 四类低基数可配置直方图桶、42 条 Prometheus 规则、分档长稳驱动、Prometheus 快照采集与 SLO 报告，见 [stability.md](stability.md) |
| 目标环境预检 | `codex/v0.3-target-preflight` | `e5aa8ebf56a5ddc7478391731951c579c7ddfa56` | 无密目标环境清单预检、参考部署清单与连接预算、生产弱配置拒绝与秘密/日志泄露检查，见 [target-preflight.md](target-preflight.md) |
| RC2 统一门禁 | `codex/v0.3-rc2-release-gate` | `b91ec80827c0eaf03f20c5089fdbde47f544158c` | P1 至 P8 证据汇总器、残留风险接受策略与正式签名策略检查，见 [rc2-release-gate.md](rc2-release-gate.md) |

集成按 idp-sync、soak-ops、target-preflight、release-gate 顺序以 `--no-ff` 合并，唯一冲突为 `docs/progress.md` 章节顺序，保留全部记录。相对 RC1 基线共 38 个文件、新增 6573 行、删除 82 行。

## 统一复验结果

| 验证项 | 结果 |
|---|---|
| `./mvnw -B -ntp clean verify`（JDK 25、隔离 PostgreSQL 18.6） | 152 项通过，0 失败、0 错误、0 跳过，耗时 45.656 秒 |
| Python 契约测试 `python3 -B -m unittest discover -s dev -p 'test_*.py'` | 81 项通过（`d883e75` 新增迁移版本动态断言测试后） |
| `promtool check rules`（Prometheus 2.55.1） | 42 条规则通过（30 条告警、12 条记录规则） |
| Compose 渲染 `dev/check-compose-config.py` | 基础与 4 种覆盖组合共 5 种通过 |
| 容器运行核查 | 进程 `uid=10001 gid=10001`，`/app/application.jar` 可读，`/app` 不可写 |
| `git diff --check` | 通过，无空白错误 |
| 远端 CI（GitHub Actions `CI`） | run `50968356848`（`26e3d1c`）、run `50968826010`（`6fc3856`）、run `50972551783`（`539d904`）与 run `50973542520`（`b914717`）在远端 Ubuntu 环境通过全量验证与许可证/SBOM 检查；首轮 job 耗时 1 分 28 秒，仅有两项非阻塞工具链弃用提示（`actions/checkout@v4` 与 `actions/setup-java@v4` 的 Node.js 20 提示、`setup-java v4` 弃用提示） |

## RC2 镜像供应链证据

| 项目 | 结果 | 证据 |
|---|---|---|
| 镜像 SBOM | 247 个组件：1 个发行版标识、108 个 Ubuntu 包、1 个 Java 运行时、137 个 Maven 运行制品；246 个已声明、0 个未知、1 个不适用；重复生成逐字节一致 | [sbom.cdx.json](../compliance/rc2/sbom.cdx.json) |
| 许可证清单 | 136 个运行时 BOOT-INF/lib 条目中 135 个与 Maven SBOM 哈希一致，1 个为 Spring Boot repackage 工具 JAR；人工归一化与补充记录随清单保存 | [image-licenses.json](../compliance/rc2/image-licenses.json) |
| 新鲜漏洞扫描 | Trivy `0.76.2`，扫描时间 `2026-12-22T04:00:02Z`，漏洞库更新于 `2026-12-22T01:12:17Z`。48 项（25 个唯一 CVE）：0 CRITICAL、0 HIGH、43 MEDIUM、5 LOW，可修复 0、未修复 48，全部为 Ubuntu 24.04 基础包，门禁 `PASS` | [vulnerabilities.json](../compliance/rc2/vulnerabilities.json) |
| 证据哈希 | `sbom.cdx.json` `fd6e293c70cf30bcb8a4b46eb9f228f03fa879c6e777ac9f2c0839d59c2377ac`；`image-licenses.json` `a5e4d88b260e1229fefefe011930c08d09b46fa38403eb3316a568903fad6e20`；`vulnerabilities.json` `3901069eeda49c88802183ba654b541b6645353d2896803b14c9e0029d53c3bc` | [rc2 README](../compliance/rc2/README.md) |
| 本地摘要与签名演练 | 回环注册表 manifest digest 与本地镜像 ID 一致；Cosign v3.1.7 正向验签退出 0、错误公钥退出 1；subject.digest 与镜像摘要一致，签名 manifest `sha256:683432d5055610e29c9a4035a9d32d14e1ddc718100966a110d63ccd5db4a99b`，bundle `sha256:0783de2867501e7dbb9bf7b245aa35da79cc04b4014c4b30f95e11ad0f07f411`；`validationOnly: true`，透明日志与时间戳阈值 0 | [signature.json](evidence/rc2/signature/signature.json)、[rc2-signature.md](rc2-signature.md) |

RC1 镜像合规产物保留在 `docs/compliance/images`，未被 RC2 覆盖。残留 48 项均为当前 Ubuntu 仓库无修复版本的 `affected` 项，不能表述为镜像无已知漏洞，发布说明与已知问题已如实列出。本地 Cosign 演练使用一次性密钥并关闭透明日志与时间戳阈值，不属于正式发布签名；本次 `v0.3.0` 开源源码发布未包含官方签名容器镜像，部署方如用于生产可按自身批准的签名方式（例如 GitHub Actions OIDC + Sigstore keyless/Rekor，或 KMS/HSM/离线密钥）完成签名与验签。

## RC2 镜像隔离演练复验

在候选镜像 `ai-capability-platform:0.3.0-rc2-e69e052` 上重跑本地隔离演练，全部通过。完整记录见 [RC2 隔离演练摘要](evidence/rc2/drills.md) 与 [verification-summary.json](evidence/rc2/verification-summary.json)。

| 演练 | RC2 结果 | 证据 |
|---|---|---|
| 解析隔离 | 损坏 PDF 无写入、停机 503、健康保持、恢复后可检索 | [drills.md](evidence/rc2/drills.md) |
| 文件加固与 AppArmor | seccomp 拒绝 AF_INET；内核 AppArmor 拒绝白名单外执行；Markdown/DOCX/PDF 正常解析；zip bomb、2049 条目 DOCX、超长文本 413 无部分写入；突发 1 成功与 7 次 `PARSER_BUSY` 无槽位泄漏；停机重启 fail-closed；profile 已卸载 | [drills.md](evidence/rc2/drills.md) |
| 真实 clamd 正向与负向 | ClamAV 1.5.5、特征库 28218（年龄 78456 秒）拒绝 EICAR，停机 503 无部分写入与恢复通过；过期特征库 28210（年龄 769703 秒）干净上传 503 且零写入；扫描容器受限与指标导出通过 | [drills.md](evidence/rc2/drills.md) |
| Worker SIGTERM 排空 | 在途 Run 15.3 秒完成，退出码 143，租约持续续期，排队 Run 保持未领取，重启后仅执行一次 | [drills.md](evidence/rc2/drills.md) |
| 逻辑备份恢复 | 223913 字节归档恢复至新库，V1–V16、所有权、ACL、文件、向量与检索一致；V15 恢复库撤权 403、源库 200；V16 IDP 事件元数据、唯一索引、有效决定索引与 3 条事件约束保留 | [drills.md](evidence/rc2/drills.md) |
| 定时备份与异地移交 | 加密备份、异地上传握手、失败保留本地对象并跳过清理、成功移交后清理过期对象、解密恢复通过 | [drills.md](evidence/rc2/drills.md) |
| WAL/PITR | 基础备份 50356 KiB（0.36 秒），提升 0.69 秒，8 个 WAL 文件 114696 KiB；V1–V16 历史、V14 聚合、V15 恢复点前撤权、V16 IDP 事件元数据及索引约束、pgvector 0.8.4 与 HNSW 保留，恢复点后写入排除 | [drills.md](evidence/rc2/drills.md) |
| 持续负载与故障注入 | 60 秒、4 客户端：全部请求零错误，accept P95 22.866 ms、dispatch P95 58.947 ms，接管 40.409 ms，全部故障注入通过并清理资源 | [stability.json](evidence/rc2/stability/stability.json) |
| 分档负载 | 2/4/6 客户端各 15 秒：三档均零错误，总体 accept P95 25.412 ms、dispatch P95 89.689 ms，六条恢复时间已记录 | [stability.json](evidence/rc2/stability-staged/stability.json) |
| 告警路由 | 42 条规则通过；隔离 Alertmanager 0.27.0 将数据库连接超时路由至 critical、解析拒绝路由至 warning | [drills.md](evidence/rc2/drills.md) |
| 本地摘要与签名 | 回环注册表摘要一致，Cosign 正反向验签通过 | [rc2-signature.md](rc2-signature.md) |

集成复验发现 `dev/check-stability.py` 仍硬编码 Flyway 最高版本为 15，与合并后的 V16 冲突。已在 `d883e75` 改为按迁移目录动态校验版本并新增契约测试；演练报告标题同步去除 RC1 字样。该修复不改变应用代码与镜像摘要。

## P1 至 P8：平台侧能力与部署方自验

本项目是开源通用 AI 平台。下表区分平台侧责任与部署方责任：平台侧已交付的通用能力、安全默认配置、工具与本地隔离证据属于开源发布候选范围；真实目标 IdP、授权语料与账单、目标规格容量、目标监控值班、异地存储/KMS、目标内核与部署配置、生产签名与放行评审由部署方（或实际部署该平台的组织）在自身环境完成，不阻断开源平台候选发布。平台不以本地合成演练冒充任何部署方的生产验收。

| 编号 | 工作项 | 平台侧已交付与已验证（绑定 `e69e052` 与本地镜像 `a9d83141b97e8b067679079540fb5ab305979e1a6676830f2ddf7195492d1708`） | 部署方自验范围（不阻断开源平台发布） | 平台侧状态 |
|---|---|---|---|---|
| P1 | 身份与撤权同步 | 签名 Webhook 撤权连接器、V16 事件表与唯一索引、活动/上一轮密钥、时间戳防重放、事件年龄、幂等、409 冲突、乱序审计保留、API 403、SSE 断流、Worker 阻断、恢复后旧令牌与旧任务失效；V15/V16 恢复保持已验证。见 [idp-sync.md](idp-sync.md) | 按自身 IdP 协议对接、密钥托管与轮换周期、时钟同步、真实传播时延、审批隔离与值班告警 | 平台侧就绪（本地模拟通过） |
| P2 | 模型质量与成本 | 交付评测、双模型比对与账单对账工具，支持授权语料、引用/拒答/字段依据、用量与逐笔账单核对；工具契约测试通过 | 提供经授权标注语料、数据外发许可，执行自身模型与账单的真实对照、限流与费用验收 | 平台侧工具就绪 |
| P3 | 容量与长稳 | 四类低基数可配置直方图桶；分档长稳驱动最多 12 档；候选镜像重跑 60 秒 4 客户端与 2/4/6 三档零错误、全部故障注入通过，六条恢复时间与 SLO 报告工具可用。见 [stability.md](stability.md)、[drills.md](evidence/rc2/drills.md) | 按自身规格、数据库、网络与并发模型执行容量、长稳、容量拐点与 SSE 长尾验收并确定 SLO 阈值 | 平台侧就绪（本地基线） |
| P4 | 监控与告警 | 42 条 Prometheus 规则通过 2.55.1 校验；12 条记录规则按 5 分钟窗口计算 P50/P95/P99，新增 6 条分位数告警；隔离 Alertmanager 0.27.0 实际路由 critical/warning 通过；Prometheus 快照采集仅 HTTPS 或回环 HTTP、私有令牌、无重定向 | 接入自身 Prometheus/Alertmanager 与值班渠道，演练触发、去重、静默、升级并校准阈值 | 平台侧就绪（规则与隔离路由） |
| P5 | 灾备与备份 | 加密定时备份与异地移交握手、逻辑恢复、WAL/PITR 工具；候选镜像重跑通过：逻辑归档 223913 字节（V1–V16、V15 撤权 403、V16 事件元数据/索引/约束保留），PITR 基础备份 50356 KiB、8 个 WAL 文件 114696 KiB、恢复点前 V15/V16 状态保留、pgvector 0.8.4 与 HNSW 一致 | 接入自身异地对象存储、KMS/HSM、对象锁，演练跨区域恢复与切换，设定并验收 RPO/RTO、持续归档与恢复点后身份决定对账 | 平台侧就绪（本地恢复） |
| P6 | 文件安全与隔离 | seccomp、AppArmor profile、解析器资源限制与严格隔离；候选镜像重跑解析隔离、seccomp 拒绝 AF_INET、内核 AppArmor 拒绝白名单外执行、压缩炸弹/条目/文本上限与槽位耗尽、真实 ClamAV 1.5.5/28218 正向与过期 28210 负向 503 零写入、Worker SIGTERM 排空 15.3 秒，profile 已卸载 | 在自身内核与容器运行时组合复验，扩大真实恶意样本集，落实目标环境 clamd 特征库刷新与回滚调度 | 平台侧就绪（本地隔离） |
| P7 | 生产配置与预检 | 生产配置失败关闭校验；`dev/check-target-preflight.py` 的 `manifest` 校验 10 类目标域与连接预算并生成无密参考部署清单；`config` 检查秘密文件权限、占位拒绝与日志泄露，只输出绑定名与配置键；模板默认 `example_template` 会被拒绝。见 [target-preflight.md](target-preflight.md) | 填写自身部署清单与秘密管理方案，执行预发布弱配置拒绝启动、秘密注入与日志不泄露实测 | 平台侧就绪（工具与模板） |
| P8 | 供应链与发布 | RC2 候选镜像完成 SBOM（247 组件、246 已声明、0 未知）、许可证清单（135 个 Maven 制品哈希一致）、新鲜 Trivy 扫描（0 CRITICAL/HIGH、43 MEDIUM、5 LOW，均有修复版本为 0）、本地回环注册表摘要推送与 Cosign v3.1.7 正反向验签；统一证据门禁、风险接受与签名策略检查工具可用；远端 CI 通过；`v0.3.0` 已发布 GitHub Release | 若部署方需要正式生产准入，按自身流程完成生产注册表不可变摘要、正式签名/透明日志或离线信任策略、残留风险书面接受与具名负责人评审 | 平台侧就绪（`v0.3.0` 源码已发布；无官方签名镜像） |

## 部署方自验范围与边界

- 目标 IdP 参数、测试身份、权限与撤权通道由部署方提供并按其协议验收；平台侧只保证通用连接器与本地模拟覆盖。
- 经授权标注语料、数据外发许可、真实模型与账单由部署方提供并验收；平台不代替部署方作数据合规或费用结论。
- 目标数据库、计算规格、存储、网络、并发与长稳由其实际部署规格决定，本地 2 CPU 合成结果不是生产容量承诺。
- 目标 Prometheus、Alertmanager、值班渠道与阈值校准由部署方接入并演练。
- 真实异地存储、KMS/HSM、对象锁、RPO/RTO 与跨区域恢复由部署方按其业务连续性要求验收；平台提供备份脚本、上传器握手与 PITR 工具。
- 目标内核、容器运行时、恶意样本集与特征库刷新要求由部署方复验；平台提供 seccomp、AppArmor profile、受限 clamd 镜像与本地演练。
- 目标部署清单、秘密管理方案与完整配置由部署方填写；`dev/check-target-preflight.py` 与示例模板帮助提前发现弱配置与泄露。
- 残留 43 MEDIUM 与 5 LOW 漏洞（48 项均无上游修复版本）应在发布说明中如实披露；对高风险或受监管的生产部署，由部署方按自身制度完成风险接受。
- 当前本地签名演练为 `validationOnly: true`，使用一次性密钥并将透明日志与时间戳阈值设为零，不能表述为正式发布签名；本次 `v0.3.0` 未发布官方签名容器镜像，部署方如用于生产需按自身策略完成正式签名与验签。
- 平台侧本地验证不构成任何部署方的生产放行证据；`v0.3.0` 开源源码已发布，目标环境的 P1 至 P8 仍需部署方自行完成。

## 开源发布收尾与部署方指引

1. 保持 `v0.3.0` 已发布提交与标签不可变，保留 `codex/v0.3-candidate`、RC1 与 RC2 历史证据；后续功能和版本开发从 `main` 开独立分支。
2. 维护者在发布前已冻结最终提交，执行全量 `clean verify`、Python 契约测试、隔离演练、SBOM、许可证清单与新鲜漏洞扫描，并在 GitHub Release 记录最终提交、JAR、证据哈希与本地演练边界。
3. `v0.3.0` 已完成 `main` 合并、标签与 GitHub Release；本次未推送官方容器镜像，后续如增加官方镜像或正式签名，应对不可变摘要重新生成证明并保留验签记录。
4. 部署方按自身环境使用 `dev/check-target-preflight.py` 与 `dev/fixtures/target-environment.example.json` 完成预检；如需正式生产准入，可按 [target-verification.md](target-verification.md) 与 [rc2-release-gate.md](rc2-release-gate.md) 记录自身目标环境的 P1 至 P8 证据、负责人评审与签字。
5. 平台文档继续如实说明本地测量边界、残留漏洞与未验证范围，持续接收部署方反馈并迭代默认配置、部署模板与预检工具。
