# 工程进度与下一步

目标变化、阻塞与验收结果随开发更新。联调前以分支名、提交和验收记录为准。v0.2 发布候选已合入 `main`，正式生产发布仍为 NO-GO，后续功能和版本从 `main` 开独立分支。

| 阶段 | 分支 | 进度与验收 |
|---|---|---|
| v0.1 内部联调 | codex/v0.1-integration | f2223d8，33 项全通过。独立 API 和 Worker 验证了默认参数、审批重放和重启后只执行一次 |
| v0.2 知识服务 | codex/v0.2-rag | V11–V13 已跑通，45 项全通过。隔离库复验审批恢复成功。Ollama embeddinggemma-2:740m 在 PostgreSQL 18.6 数组精确检索和 pgvector 0.8.4 路径各通过 3 项集成测试 |
| v0.2 模型联调 | codex/v0.2-model-integration | a266f23 已推送，基于 758c2e7 集成。DeepSeek V4 Flash 和本地 Qwen 各完成生成、提取两次真实调用，字段证据通过，均返回 token 用量。费用未核对 |
| v0.2 存量升级与检索验收 | codex/v0.2-rag-validation | 从 3a77723 开发，升级修复 fe40840 已推送。V10 双应用、多代次数据升级至 V13 后，普通 PostgreSQL 和 pgvector 各通过 4 项知识集成测试。对照评测 a2ced4b 已推送，待目标语料验收 |
| v0.2 JWT 隔离 | codex/v0.2-jwt-isolation | 基于 f0bf716。12 项专项验证通过，目标 IdP 待联调 |
| v0.2 运行期权限 | codex/v0.2-runtime-access | 基于 3b0e8d3。8 项 JWT 与 6 项运行期专项测试通过，未进行合并验收 |
| v0.2 文件扫描 | codex/v0.2-file-scanning | 基于 f27493a。7 项上传、解析和扫描专项验证通过，真实 clamd 待验收 |
| v0.2 解析隔离 | codex/v0.2-parser-isolation | 基于 fe600e8。15 项解析/扫描单元与专项测试、1 项文件入库到检索集成测试通过；隔离 Compose 验证错误文件、解析器停机无写入、健康保持与恢复检索，临时资源已清理。候选阶段已在候选镜像上复验，真实恶意样本、内核级沙箱和容量待验收 |
| v0.2 生产稳定性 | codex/v0.2-production-stability | 基于 d851860。4 项 Worker 停机专项与 9 项 JWT 隔离集成测试通过，Compose 配置校验通过。候选阶段已补真实 `SIGTERM` 长任务排空证据，生产监控接入和容量待验收 |
| 仓库基础设施 | codex/repository-infrastructure | 基于 18ea8f2。MIT 许可证（版权 Caspian）、贡献与安全策略、变更记录、CI、依赖更新、问题与 PR 模板、代码所有者及编辑规范已完成；本地工作流、YAML、链接与敏感信息静态校验通过 |
| 开源依赖证明 | codex/open-source-compliance | 基于 1b232e4。190 个 Maven 组件（18 直接、172 传递）生成 CycloneDX 1.6 SBOM、许可证清单与第三方声明；核对 3 处 BSD 映射、12 个复核项及 3 组嵌入组件，testcontainers 测试依赖中的内嵌许可冲突已明确标记。`--check` 重新解析并二次生成逐字节一致 |
| v0.2 发布候选 | codex/v0.2-release-candidate | 交付提交 a4b9db0 已通过远端 CI 并快进合入 `main`。候选代码 0f3f319 完成 78 项全量测试与隔离演练，补充发布就绪判断、监控告警、发布回滚、备份恢复、真实 `SIGTERM` 和镜像级 SBOM。内部联调 GO，正式生产发布仍为 NO-GO |
| v0.3 发布工程 | codex/v0.3-release-engineering | 基于 `main` 的 `7a07d78`。代码提交 `edc62c7` 确定为 `0.3.0`，固定基础镜像摘要与可复现归档时间戳，运行镜像切换 Ubuntu 24.04 并关闭 12 个未知许可证项。最终本地镜像 247 组件、246 已声明、0 未知；新鲜扫描 0 HIGH/CRITICAL、43 MEDIUM、5 LOW 无上游修复。78 项全量测试通过，完成本地回环注册表不可变摘要推送、Cosign 离线签名与正反向验签。正式注册表发布、生产签名信任根、残留风险接受与最终合并候选复验仍待完成 |

## 2026-12-21 变更与证据

- v0.3 发布工程阶段完成代码与证据提交。被测代码提交 `edc62c72aa0045d81086d02cce817e4d21a36a4c`（架构基于 `bfb6be3`）在 JDK 25、Colima PostgreSQL 18.6 Testcontainers 下执行 `./mvnw -B -ntp clean verify`，78 项测试全部通过，其中 48 项 PostgreSQL 集成测试、30 项单元与专项测试，0 失败、0 错误、0 跳过，耗时 32.807 秒。POM 固定 `project.build.outputTimestamp` 后，同 JDK 连续两次打包的 JAR 字节一致（SHA-256 `743a46367fc0d9ddff96d09d1dfa2980e848272407e109dbff05cf9335f7a6ae`）；容器构建阶段 JDK 25.0.4.1 与宿主 JDK 25.0.2 的压缩字节不同，但 477 个条目的解压内容、CRC、大小和时间戳完全一致。证据详见[发布工程准入证据](production-readiness/release-engineering.md)与[验证摘要](production-readiness/evidence/release-engineering/verification-summary.json)。
- 最终本地候选镜像 `ai-capability-platform:0.3.0-candidate-edc62c7` 的镜像 ID 与 OCI manifest digest 为 `sha256:2fb79904a3e2b19ca87eaab5968d05c677fab4dd06d8af1b2a1c061de52f2202`。构建阶段与运行阶段分别固定 Maven 与 `eclipse-temurin:25-jre-noble` 基础镜像摘要；运行阶段安装 4 个 Ubuntu 安全更新 `dpkg 1.22.6ubuntu6.7`、`login/passwd 1:4.13+dfsg1-4ubuntu3.4`、`perl-base 5.38.2-3.2ubuntu0.9`。镜像 SBOM 含 247 个组件，包括 108 个 Ubuntu dpkg 包、1 个 Eclipse Temurin JRE 25.0.5.1+2-LTS、137 个 Maven 运行制品与 1 个发行版标识；246 个声明许可证，0 个未知，1 个不适用，0 个复核项。此前 v0.2 的 12 个未知项来自 Ubuntu 26.04 的 Pebble 与 Go 模块，切换基础镜像后真实移除，未使用忽略规则。`./scripts/generate-image-sbom.sh --check ai-capability-platform:0.3.0-candidate-edc62c7` 逐字节一致，`./scripts/generate-compliance.sh --check` 验证 190 个 Maven 组件与 3 个产物一致。
- 新鲜漏洞扫描使用 Trivy `0.76.2` 与更新于 `2026-12-21T01:14:49Z` 的漏洞库，最终扫描时间 `2026-12-21T06:32:17Z`。加固前预候选镜像检出 59 项（2 HIGH、52 MEDIUM、5 LOW，其中 11 项可修复）；加固后最终镜像为 0 CRITICAL、0 HIGH、43 MEDIUM、5 LOW（25 个唯一 CVE、16 个 Ubuntu 基础包、48 项均无修复版本、Java JAR 0 项），门禁 `PASS`。详细记录在[漏洞报告](compliance/images/vulnerabilities.json)与[修复证据](production-readiness/evidence/release-engineering/vulnerability-remediation.json)。剩余 MEDIUM/LOW 风险仍需安全负责人书面接受，不能据此声明镜像无已知漏洞。
- 本地回环注册表 `registry:3` 推送最终镜像后，回读 manifest digest 为 `sha256:2fb79904a3e2b19ca87eaab5968d05c677fab4dd06d8af1b2a1c061de52f2202`，与本地镜像 ID 一致。使用 Cosign `v3.1.7` 和一次性密钥签名后，正向验签退出 0 且 `docker-manifest-digest` 匹配，错误公钥反向验签退出 1（`Found: 0, Expected 1`），签名 manifest digest 为 `sha256:471c9afe8d5a9c9601f888ff04f74756fd109d0cb2a28c59d30341fef31f5b6e`。离线验证配置跳过 Rekor 与时间戳，仅用于本地密码学验证，不能作为生产验签策略；一次性私钥未提交且密钥卷已删除。生产注册表发布、正式 KMS/HSM 签名、透明日志策略与发布授权仍未完成，记录在[验签证据](production-readiness/evidence/release-engineering/cosign-validation-verify.json)。
- 发布候选集中在 `codex/v0.2-release-candidate` 上完成。被测代码 `0f3f319` 经 JDK 25 与 Colima 隔离 PostgreSQL 运行 `./mvnw -B -ntp clean verify`，78 项测试全部通过，其中 48 项 PostgreSQL 集成测试、30 项单元与专项测试，零失败、零错误、零跳过。完整判断与生产阻断项记录在[发布候选验收与 Go/No-Go](release-readiness.md)。交付提交 `a4b9db0` 的远端 CI 通过后，经明确合并授权以快进方式合入 `main`，尚未正式发布生产。合并前主线基线 `ff79d68` 的历史验收结果保持不变。
- 候选镜像 `ai-capability-platform-rc-image:0f3f319` 为 Linux `arm64`，本地镜像 ID 为 `sha256:fe10ba7e7b0b6aebad3553de0e3b21f2df452a9818113465621260fda1e066d9`，应用 JAR SHA-256 为 `18fe3720e7e87b84224809985e33d9a0f7692aaad224ce9400d3ae7b5de6a6f4`。候选阶段只新增运维文档、演练脚本、Prometheus 规则和合规证据，未修改业务代码、数据库迁移或镜像输入。
- 解析隔离候选复验通过。损坏 PDF 返回 422 且不写入知识索引；解析器停机后上传返回 503，API 健康保持 `UP` 且无文档写入；解析器恢复后可上传并检索。临时容器、网络、卷与端口已清理。真实恶意文件、病毒库、seccomp、AppArmor 与目标容量仍未验收。
- 真实 Worker `SIGTERM` 演练通过。位于 Worker 网络命名空间内的合成延迟模型保持一个 Run 跨租约续期，发送真实终止信号后该 Run 在 15.2 秒完成，退出状态为 143，租约继续前移，排队 Run 在停机期间保持 `QUEUED`、`READY` 和 0 次尝试，重启后的 Worker 只执行一次排队任务。该证据覆盖普通 Run，不包含工作流、评测和真实模型停机。
- PostgreSQL 逻辑备份恢复演练通过。真实 `pg_dump --format=custom` 归档包含 V1 至 V13 历史和 3 条向量，在全新 PostgreSQL 18.6 实例通过单事务 `pg_restore` 恢复。Flyway 历史、表所有权、文档修订、ACL、文件 SHA-256、索引代次、片段和向量一致，源库备份后的删除与更新没有进入恢复库，恢复 API 的检索、原件下载与受限文档隔离通过。WAL/PITR、异地备份、大规模数据与持续 RPO/RTO 尚未验证。
- 监控与告警已补齐候选证据。真实 `/actuator/prometheus` 输出核对了解析可用槽位、拒绝计数、解析耗时、HTTP、HikariCP、JVM、进程和磁盘指标。`ops/prometheus/alerts.yml` 的 14 条规则通过 Prometheus `promtool check rules`。当前 HTTP 端点不导出直方图桶，规则监测平均延迟。Compose Worker 不监听 HTTP，队列与租约仍需数据库只读聚合监控。规则尚未接入目标告警平台，阈值尚待目标负载校准。
- 镜像级合规证明已生成并复现。`./scripts/generate-compliance.sh --check` 验证 190 个 Maven 组件及 3 个提交产物逐字节一致。`./scripts/generate-image-sbom.sh --check ai-capability-platform-rc-image:0f3f319` 验证 CycloneDX 1.7 镜像 SBOM 与镜像许可证清单逐字节一致。镜像包含 257 个组件，244 个有许可证元数据，12 个 Pebble 与 Go 模块许可证未知，1 个发行版标识不适用。135 个内嵌 Maven JAR 与 Maven SBOM 的 SHA-1、SHA-256 完全一致，人工校正依据、3 项许可证表述差异与复核项记录在[镜像合规说明](compliance/images/README.md)。
- 配置与回滚检查完成。候选程序与 `compose.parser.yaml`、`compose.clamd.yaml` 组合通过 Compose 配置解析。隔离 PostgreSQL 18.6 上候选程序先迁移至 V13，`ff79d68` 旧程序连接同库可以启动并返回健康。该结果不证明旧程序识别 V11 `readers` ACL 或 V12 文件对象，存在受限文档时直接回滚到主线可能扩大可见范围，回滚边界记录在[发布与回滚手册](operations/release-and-rollback.md)。
- 生产发布仍为 **NO-GO**。剩余阻断项包括目标 IdP 与权限传播、真实模型费用质量与降级、目标环境容量稳定性、生产监控路由、PITR 与异地备份、真实恶意文件与内核级隔离、生产配置失败保护，以及正式版本、漏洞扫描、镜像签名与注册表不可变摘要。未改动或读取任何真实凭据。

- 目标与署名更新：用户选择 MIT 许可证，版权署名 `Caspian`，并将本仓库后续 Git 提交作者设为 `Caspian`，已推送历史不改写。仓库基础设施与开源依赖证明分别使用独立分支并行推进，解析隔离继续在当前联调链分支收尾。

- 仓库基础设施已补齐 MIT LICENSE、贡献指南、安全策略、变更记录、CI、Dependabot、CODEOWNERS、Issue/PR 模板与 EditorConfig。CI 在 Ubuntu 上以 Temurin JDK 25 注册 Maven Toolchain 并运行 `./mvnw -B -ntp clean verify`，权限仅为 `contents: read`，检出后不保留凭据且不注入任何密钥。`actionlint`、YAML 解析、工具链脚本 Shell/XML 校验、本地 Markdown 链接和敏感信息与本机路径扫描均通过；远端工作流尚未实际运行。

- 开源合规阶段在 POM 中补充 MIT 许可证、项目主页、SCM 与问题跟踪元数据（`c6c4a08`），修正 SBOM 根组件继承父 POM 许可证和仓库地址的问题；固定使用 `cyclonedx-maven-plugin:2.9.3` 与 `maven-dependency-plugin:3.11.0` 生成 CycloneDX 1.6 JSON、机器可读依赖许可证清单和 `THIRD_PARTY_NOTICES.md`，CI 增加 `./scripts/generate-compliance.sh --check` 防漂移步骤。
- 依赖许可证核对覆盖实际解析的 190 个 Maven 组件：直接依赖 18 个、传递依赖 172 个，Maven 作用域为 compile 139 个、runtime 9 个、test 42 个，无缺失许可证字段。发现 CycloneDX 对 `antlr-runtime:3.5.3`、`ST4:4.3.4` 与 `archunit:1.5.1` 的 BSD 标识不准确，已按上游许可证页面和固定版本源码文件头校正为 `BSD-3-Clause` 并保留原始值与证据。另有 12 个多许可证或条件性许可证复核项，不替上游推定适用关系。
- 嵌入组件人工复核覆盖 PostgreSQL JDBC（4 个 OnGres 组件，BSD-2-Clause）、docker-java zerodep（3 个 Apache HttpComponents 组件，Apache-2.0）和 testcontainers（FastDoubleParser 内嵌许可文件相互冲突，BouncyCastle 重打包类未见可读纯文本许可文件）。testcontainers 为 test 作用域，当前不进入运行制品；该项在清单中保留为 `needs-review`，带入任何分发物前需完成上游复核。
- 合规验证：生成器核对 Maven 依赖树与 SBOM 坐标集合、直接/传递关系、作用域、许可证、依赖图引用、SHA-256 与人工复核项；`./scripts/generate-compliance.sh --check` 使用固定时间戳重新解析 Maven 并生成到临时目录，三个产物与已提交文件逐字节一致。该阶段未修改业务代码或数据库迁移，未重跑全量 `clean verify`，也未合并或发布。
- 边界：SBOM 覆盖 Maven 第三方制品，不包含 Maven 构建插件、Docker 镜像与操作系统包、PostgreSQL 扩展、外部模型/IdP 服务，也不等同于完整二进制成分分析；工程清单不构成法律意见。发布前仍需完成镜像级 SBOM、保留上游 LICENSE/NOTICE，并按复核清单确认分发义务。

- 文件解析隔离默认改为每份上传启动独立 `--parse-once` 子 JVM，限制堆、直接内存和 CPU 可见数，清空环境并在成功、失败、超时或异常退出后回收。解析子进程纳入超时范围，超时可靠关闭 Unix 连接并终止进程；单次解析不会复用失败进程。新增协议长度与 UTF-8 校验、并发上限、结构化 503 错误码与 Micrometer 指标。
- 新增可选解析服务容器覆盖配置：同一镜像以 `--parser-server` 接入私有 Unix 套接字，容器无网络、非 root、只读根文件系统、丢弃能力并限制 CPU、内存、PID 和临时目录，每个文件仍由内部独立子 JVM 解析。API 在解析器不可用时保持非文件接口与健康检查可用，上传在解析阶段失败后不写原件或知识索引。
- 解析隔离验证：`IsolatedFileParserTest` 9 项与扫描/解析测试合计 15 项通过，覆盖真实子进程、畸形响应、超大长度、启动失败、非零退出、阻塞管道写入超时杀进程、并发占满、槽位回收、协议映射和 Unix 套接字关闭。隔离 PostgreSQL 集成测试验证上传、权限与检索路径。临时 Compose 冒烟验证损坏 PDF 返回 422、解析器停机返回 503 且无文档写入、API 健康保持 `UP`、解析器恢复后可上传检索，退出后容器、网络和卷已清理。
- 隔离边界：子 JVM 模式仅提供 JVM 资源和环境隔离；Compose 参考配置提供容器边界，但每个子进程共享解析容器命名空间，不等同于每文件独立内核沙箱。尚未验证 seccomp/AppArmor、真实恶意文件与病毒库、容量负载、OCR、异步解析队列或历史文件重扫。

- 生产稳定性阶段补齐 Prometheus 注册库与真实指标端点，存活和就绪探针在 JWT 模式下保持匿名，指标抓取要求标准 `scope` 含 `platform.metrics.read`。实测无令牌返回 401、普通业务令牌返回 403、专用作用域返回 200 且包含 `knowledge_parser_available`。
- Worker 停机改为先停止领取并保持 Run 租约续租，等待已受理 Run、工作流和评测在 30 秒内排空，超时才强制中断并最多再等 5 秒；领取与停机使用同一生命周期锁，避免停机窗口内领取后无法提交。Compose 增加 init、崩溃重启和与 30 秒应用窗口匹配的 75 秒停止宽限期，并开放 Worker Run 并发配置 `PLATFORM_RUNTIME_MAXIMUM_PARALLEL_RUNS`。
- 稳定性专项：`WorkerServiceTest`、`WorkflowWorkerServiceTest`、`EvaluationWorkerServiceTest` 共 4 项通过，其中受控任务验证停机期间租约持续续租、已受理任务排空且不再领取新任务；完整 JWT 隔离集成测试类 9 项通过，覆盖探针公开与指标作用域权限；Compose 覆盖配置校验通过，打包该候选的临时镜像复跑隔离 Compose 冒烟通过。尚未进行真实长任务 SIGTERM 端到端、告警规则、负载容量、备份恢复或目标监控平台接入。

- 新增可选本机 clamd 扫描，启用后只有明确放行才进入解析。Unix 套接字测试服务验证分块、拒绝、异常、超时、并发上限和资源释放。默认关闭，未安装真实引擎，尚未验证病毒库或 Linux 挂载。

- 运行期专项验证覆盖临时 OIDC 公钥轮换、Run 订阅过期与停用断流、已领取任务停用后阻止提交与释放预算、已批准工作流停止派发，以及停用应用的评测失败。实际 IdP 密钥缓存传播时间、个人权限撤销和在途外部请求仍需目标环境验证。

- 新增 JWT 受众与必填过期时间校验，按请求复核租户和应用是否启用。临时 OIDC 发现服务、签名令牌及 PostgreSQL 覆盖 5 项身份与权限场景，知识服务 6 项、工具注册 1 项一并通过。修正 README 工具示例遗漏的 2020-12 声明。未验证真实 IdP、公钥轮换、长任务续权及生产流量。

- 复现并修复旧库升级后增量写入可能改用历史片段的问题。优先复用当前代次映射，保留已生成向量。验证跨应用隔离、撤权后回滚与重新授权。未修改已发布的 Flyway 脚本。

- 联调范围从离线模型扩展到云端与本地双模型。云端只使用合成输入，知识证据选择限定在本地。两个环境各用隔离数据库与独立 API、Worker。
- 知识服务首版 f1b0fdf，后续 758c2e7 增加本地向量。模型联调分支在合入这两项后完成 48 项测试，含 34 项集成测试，零失败、零跳过。
- PostgreSQL 18.6 + pgvector 0.8.4、embeddinggemma-2:740m 与 qwen3.5:9b-mlx 实测返回正确退款期限，引用区间与原文一致。撤权后返回 INSUFFICIENT_EVIDENCE。测试服务已停止。
- 最新开发节奏按风险分级。低风险变更静态审阅，涉及权限、密钥、迁移、并发、外部服务时运行针对性回归，合并和发布前集中全量验收。未验证变更单列，旧结果仅对应原版本。按阶段汇报，已取消定时提醒。

- 对照评测以可见片段全量向量覆盖为前提，返回两路质量指标和检索 P95。普通 PostgreSQL 的 10 项问答相关测试通过，pgvector 与本地 Ollama 的 5 项集成测试通过，使用合成样本。

- 并发撤权专项已通过。独立读者线程暂停在选证阶段，另一事务提交撤权后再恢复。原读者收到空引用和拒答，保留权限的主体仍能读取。仅选证器用测试替身控制时序，权限和检索使用 PostgreSQL。
- 仓库未发现目标产品标注集。当前开发分支仅完成上述专项检查，尚未进行合并或发布验收。

## 后续验收顺序

1. 以已合入 `main` 的 v0.2 交付提交 `a4b9db0` 为基线，后续版本和功能开发分别创建独立分支。任何后续代码或配置变化都需要重新绑定提交并执行相应验证。
2. 开启下一阶段生产准入，关闭[发布候选验收与 Go/No-Go](release-readiness.md)中的 P1 至 P8。优先对接目标 IdP，使用目标产品标注数据比较词项与混合检索的 Recall@K、MRR、空结果率和延迟，并完成模型费用与质量核对。
3. 在目标环境完成容量、长稳与故障注入，接入生产监控和告警路由，建立包含 WAL/PITR、异地保存与定期恢复演练的备份策略。
4. 完成真实 clamd 特征库与恶意文件、seccomp/AppArmor、生产配置失败保护、正式版本确定、新鲜漏洞扫描、镜像签名和不可变摘要发布。全部通过后再申请正式生产发布。
