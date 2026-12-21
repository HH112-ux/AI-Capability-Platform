# 工程进度与下一步

目标变化、阻塞与验收结果随开发更新。联调前以分支名、提交和验收记录为准。主线保留在 M4 基线 ff79d68。

| 阶段 | 分支 | 进度与验收 |
|---|---|---|
| v0.1 内部联调 | codex/v0.1-integration | f2223d8，33 项全通过。独立 API 和 Worker 验证了默认参数、审批重放和重启后只执行一次 |
| v0.2 知识服务 | codex/v0.2-rag | V11–V13 已跑通，45 项全通过。隔离库复验审批恢复成功。Ollama embeddinggemma-2:740m 在 PostgreSQL 18.6 数组精确检索和 pgvector 0.8.4 路径各通过 3 项集成测试 |
| v0.2 模型联调 | codex/v0.2-model-integration | a266f23 已推送，基于 758c2e7 集成。DeepSeek V4 Flash 和本地 Qwen 各完成生成、提取两次真实调用，字段证据通过，均返回 token 用量。费用未核对 |
| v0.2 存量升级与检索验收 | codex/v0.2-rag-validation | 从 3a77723 开发，升级修复 fe40840 已推送。V10 双应用、多代次数据升级至 V13 后，普通 PostgreSQL 和 pgvector 各通过 4 项知识集成测试。对照评测 a2ced4b 已推送，待目标语料验收 |
| v0.2 JWT 隔离 | codex/v0.2-jwt-isolation | 基于 f0bf716。12 项专项验证通过，目标 IdP 待联调 |
| v0.2 运行期权限 | codex/v0.2-runtime-access | 基于 3b0e8d3。8 项 JWT 与 6 项运行期专项测试通过，未进行合并验收 |
| v0.2 文件扫描 | codex/v0.2-file-scanning | 基于 f27493a。7 项上传、解析和扫描专项验证通过，真实 clamd 待验收 |
| v0.2 解析隔离 | codex/v0.2-parser-isolation | 基于 fe600e8。15 项解析/扫描单元与专项测试、1 项文件入库到检索集成测试通过；隔离 Compose 验证错误文件、解析器停机无写入、健康保持与恢复检索，临时资源已清理。真实恶意样本、内核级沙箱和容量待验收 |
| v0.2 生产稳定性 | codex/v0.2-production-stability | 基于 d851860。4 项 Worker 停机专项与 9 项 JWT 隔离集成测试通过，Compose 配置校验通过。真实长任务停机、监控接入和容量待验收 |
| 仓库基础设施 | codex/repository-infrastructure | 基于 18ea8f2。MIT 许可证（版权 Caspian）、贡献与安全策略、变更记录、CI、依赖更新、问题与 PR 模板、代码所有者及编辑规范已完成；工作流、YAML、链接与敏感信息静态校验通过，远端 CI 待运行 |
| 开源依赖证明 | codex/open-source-compliance | 基于 1b232e4。190 个 Maven 组件（18 直接、172 传递）生成 CycloneDX 1.6 SBOM、许可证清单与第三方声明；核对 3 处 BSD 映射、12 个复核项及 3 组嵌入组件，testcontainers 测试依赖中的内嵌许可冲突已明确标记。`--check` 重新解析并二次生成逐字节一致，待提交推送核对 |

## 2026-12-21 变更与证据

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

1. 合并前对候选版本集中跑全量构建与隔离验收，覆盖 V10 存量库升级、并发撤权、审批恢复、双模型与本地 RAG。发布前再用发布候选复验。
2. 用目标产品标注数据比较词项与混合检索的 Recall@K、MRR、空结果率和延迟。当前样例仅用于功能回归。
3. 对接目标 IdP，验收跨租户、应用、主体和审批人隔离，复核敏感内容外发规则。
4. 上线前验证费用回执、容量、备份恢复、真实 clamd 与恶意文件样本、生产编排的解析隔离、撤权后的衍生数据清理。通过后再决定合入主线。
