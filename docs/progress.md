# 工程进度与下一步

## 2026-12-28 v0.4.0-beta.4 预发布复验

- 分支 `HH112-ux/release-v040-beta4` 从 beta.3 发布提交 `14f203d5430e32cbd61f465d8a9c2566312f5d3a` 承接四期联合增量，上游 31 项校验通过。仅发布独立分支、附注标签和 GitHub 预发布。试用暂停，不部署，不改 main 与稳定版。下文为各阶段历史记录。
- 临时 Colima 仅在实例内恢复 DHCP 解析。通过 TLS 按摘要拉取 `public.ecr.aws/docker/library/postgres@sha256:e3d24f6906d0760bf4da0dae872415391ededefad23fd471c47dc53b0ddf3c42`，版本 18.6。关闭 Ryuk 与 Testcontainers 环境预检。JDK 25.0.2 执行 `./mvnw -o -B -ntp verify` 成功，66 份 XML 共 321 项，315 通过，零失败与错误。未设置 k01.port、k02.vision 和 k02.port，依次跳过 K01ReplayTest 1、ScanParserTest 2、ScanUploadIntegrationTest 3 项。容器清空，临时实例连同磁盘及配置已删除。
- Surefire 在 System.exit(0) 后等候 30 秒强停测试子 JVM，线程栈显示 Spring 关闭钩子等待 Hikari。单独以隔离库启动成品，健康与契约端点正常，SIGTERM 后 0.334 秒退出 143，日志显示 Tomcat Graceful shutdown complete 和 HikariPool-1 Shutdown completed，端口释放。未验在途排空。
- 成品 SHA-256 为 `550e45ff7fe4a3e1ed3a0ecfddc34fc8932a19f2986a7c287db68076060b7776`，由附注标签及 Release 说明绑定发布提交。源代码及测试与四期候选一致，切换版本、构建脚本、夹具、合规清单和文档，更新三期与四期联合清单。P02 两轮与 Python 94 项通过，运行时 OpenAPI 与快照一致，四份来源精确合并为 79 个操作、74 条路径、99 个模式，兼容 beta.3。
- 在 PostgreSQL 16.15 空库和 beta.3 成品初始化的 V24 库上分别通过 X01 问数、X02 音频、X03 命名部署回归。旧包 SHA-256 对照 GitHub，源码及新旧包 24 项 SQL 逐字节一致。W01 浏览器模拟与实连、W03 画布及前后端分支汇合、重启防重通过。
- W04 两库各 16 次批准只恢复一次，W02 从 V21 升级后并发批准、拒绝、混合决定、超时与撤权通过。合成库、进程和身份已清理。Gitleaks 8.30.1 对发布源码及成品资源无发现，198 组件合规文件可复现。Trivy 0.76.2 使用 2026-12-28 漏洞库和 2026-12-21 Java 索引，成品 150 条及 SBOM 199 条包记录未检出已知漏洞。
- 仅隔离合成验证。真实模型、OCR、账单、生产身份、移动真机、生产迁移与长稳均未验证。下一步核对远端分支、附注标签、预发布附件回下载摘要与稳定标记。回退使用 beta.3 及独立空库或升级前 V24 快照。

## 2026-12-28 v0.4.0-beta.3 预发布复验

- 发布分支 `HH112-ux/release-v040-beta3` 以 `e2ecbd1` 为基线承接 W01–W04。复核 W01、W02、演示夹具与联合清单，改版前 601 个文件与联合来源一致。更新构建和脚本的版本、OpenAPI 版本、发布文档和合规文件。应用、SQL 与测试代码保持来源内容。成品 JAR SHA-256 为 `1fef43166dd936fe0fa0bfe23106f18ea5095fb34a59d9016ca0938857a8c2d8`。发布提交由附注标签和预发布说明绑定。
- 临时 Colima 初次拉取失败，仅在临时实例恢复 DHCP 的 DNS。Docker Hub 超时后保留 TLS 校验，改用官方 `public.ecr.aws/docker/library/postgres:18.6`，摘要 `sha256:e3d24f6906d0760bf4da0dae872415391ededefad23fd471c47dc53b0ddf3c42`。未启用 Ryuk 及 Testcontainers 环境预检。JDK 25.0.2 执行 `./mvnw -o -B -ntp verify` 成功，63 份 XML 共 295 项，289 通过，零失败及错误。未配置 K01/K02 专用库端口与 OCR 程序，跳过 K01ReplayTest 1 项、ScanParserTest 2 项、ScanUploadIntegrationTest 3 项。无残留容器，已清理临时实例、磁盘及配置。
- 延续 beta.2 测试清理问题，测试结束 30 秒后 Surefire 强制停止测试子 JVM，线程栈显示 Spring 正等待 Hikari 关闭。单独在隔离库启动成品，健康、契约、应用列表、停用与拒绝请求符合预期，SIGTERM 后 0.347 秒退出 143，Tomcat、连接池及端口均关闭。未验在途任务排空。
- Python 94 项、P02 两轮、三份 OpenAPI 基线 75 个操作、W01 模拟及实连、W03 画布通过。PostgreSQL 16.15 合成库验证空库、V21、V22 到 V24，W02 并发决定、W03 分支汇合和重启防重、W04 两库各 16 次并发批准仅恢复一次、撤权与超时通过。JAR 中 24 个迁移与源码相同。详情及场景边界参见[来源验收](phase3/full-integration.md)。
- 合规文件 198 组件可复现。Trivy 0.76.2 使用 2026-12-28 漏洞库和 2026-12-21 Java 索引，成品 JAR 150 条、SBOM 199 条包记录均无已知漏洞。Gitleaks 对源码、成品资源和附件无发现。下一步仅推送专用分支和附注标签，核对预发布附件、主线与稳定标记。试用暂停。真实模型、OCR、账单、身份、移动真机和生产迁移均未验。回退使用前版与独立空库或 V21 快照。

## 2026-12-28 第四阶段联合候选 · 工作项 53

分支 `HH112-ux/phase4-full-integration`，HEAD `dea48c0`。已核对三期联合 V24 和 X03、X01、X02 清单，按顺序只读引入。JAR `9678bbd9…25907` 与旧包 SQL 均为 V1–V24，逐字节一致。首轮 X03 先于联合快照落盘启动，契约比对失败。导出 79 操作联合契约后双库重跑通过。X01、X02 双库、W02 至 W04、P02、Maven 专项 105 项及 Python 94 项通过。Gitleaks 和敏感模式扫描无发现，已清理本轮服务与身份。详见[联合验收及复演](phase4/full-integration.md)与[差异清单](phase4/full-integration.sha256)。下一步由协调方复核未提交工作树。仅验证离线合成数据，未做生产或发布级全量验证，未提交、推送、合并或部署。

## 2026-12-28 X02 多模态 · 工作项 52

- 分支 `HH112-ux/phase4-x02`，HEAD `dea48c0`。只读复制三期联合候选（`e2ecbd1` + W01–W04，V24），见 [X02 契约](x02-contract.md)。选用合成 PCM WAV 与离线分段桩，不新增迁移。隔离 PostgreSQL 空库和旧 JAR 创建的 V24 库均通过，覆盖时间戳、摘要、撤权、删除、隔离、账本及审计。Maven 专项 22、Python 94、P02 和 77 操作 OpenAPI 兼容检查通过。详见[验收、复演与 SHA-256](phase4/x02/README.md)。未跑全量 Maven、生产环境或其他四期分支联合验证；集成时重新生成快照并全量回归。未提交、推送、合并或部署。

## 2026-12-28 X01 智能问数 · 工作项 51

分支 `HH112-ux/phase4-x01`，HEAD `dea48c0`，只读承接三期联合候选（e2ecbd1 + W01–W04，联合清单核对通过）。[X01 契约](x01-contract.md)限定合成只读快照与本地隔离 PostgreSQL，沿用 V24。首轮空库及旧包升级库各通过 8 道核数、16 项非法输入和并发预算检查。收紧日期格式，增加预算等待后鉴权及主体停用用例，最终 JAR 双库各通过 8/8 核数、17 类非法输入、跨租户与主体撤权、预算与审计，最后一笔额度并发 12 次仅成功 1 次。Maven 12 项、Python 94 项通过，P02 固定端口占用后改动态端口复跑两次通过，OpenAPI 77 操作通过。详见[证据与复演](phase4/x01/README.md)。服务与临时身份已清理。待协调方复核增量并整合契约，未做发布级全量、真实外部或生产验证，无提交或发布。

## 2026-12-28 第四阶段 X03 · 工作项 50

- 分支 `HH112-ux/phase4-x03`，HEAD `dea48c0`。已核对三期联合清单，承接 `e2ecbd1` 加 W01–W04 的 V24 联合工作树。仅本地模拟 vLLM 命名部署，复用 Spring AI、评测及账本，无迁移。未提交、推送、合并或部署。
- X03 JAR `16eadb73…b6c3c` 上空库与三期 V24 升级通过，新旧部署同批 3/3 与 2/3，模拟费用 144 与 72 微单位。已验证未定价 UNKNOWN、流中断、取消传播、无效输出、回滚追溯、禁用阻断。Maven 专项 80 项、Python 94 项、OpenAPI 75 项操作通过。临时服务和身份已清理。未做真实模型、账单、生产或全量容器验证。下一步由协调方按 [X03 证据与清单](phase4/x03/README.md) 复核。

## 2026-12-28 三期联合候选 · 工作项 48

- 分支 `HH112-ux/phase3-full-integration`，HEAD `dea48c0`。只读承接 `e2ecbd1` 上的 W01/W02 工作树，再按清单引入 W03 和 W04。仅本地离线复验，不提交、推送、合并或部署。
- 单 JAR 打包及 9 项 Maven 专项通过。三条迁移路径、W02 至 W04 后端回归、联合 OpenAPI 和 Python 测试通过。W03 画布曾错过运行中状态，调整冒烟夹具并加强双分支断言后，W03 与 W01 实连连续两轮通过，W02 V21 升级再次通过。Gitleaks 无发现，本轮服务与身份已清理。详见[联合验收、摘要与复演](phase3/full-integration.md)。下一步由协调方复核未提交差异，未做生产或容器全量验证。

## W04 多步骤 AI Agent

HH112-ux/phase3-w04，自 dea48c0 接续 W02，见 [变更契约](w04-contract.md)。本阶段仅本地合成模型与工具验证，待空库及升级库回归，不提交或发布。

首轮离线构建通过。W02 空库审批回归通过。W04 修正测试跨主体误轮询后，空库及含 W02 授权的 V22 升级库均通过多步、限额、拒绝、取消、并发审批和撤权场景。下一步增加审批通过至恢复之间撤权的专测并复验，尚未验证 W03 联合迁移、真实模型与账单。

专项复验发现两项边界。相同 target 下并行打包可能使另一个进程读取嵌套 JAR 报 EOF，改为串行后 W02 V21 升级回归通过。V22 升级复测时总截止时间在读取审批回执期间经过，安全终止但原因错误记为提案到期。已增加回执读取后的截止时间复核及三次重复断言，待同一构建重跑。

W04 本地验收完成，工作树未提交。JAR SHA-256 `93bdadeb85e4551bd70c7af435cf278321c141b1625c005d7563d3de926e78b3` 在 JDK 25.0.2、PostgreSQL 16.15 上串行通过 W04 空库、V22 升级和 W02 V21 升级。两库共六次总超时原因正确，另验证审批后撤权阻断与 16 次并发决定单次恢复。已回收临时服务及身份。详见[复演与证据](phase3/w04/README.md)。下一步由整合区按差异清单复核，先 V23 后 V24，重生成联合 OpenAPI 并跑集成验证。未测真实模型、IdP、账单或发布级全量回归，未推送、合并、部署。

## 2026-12-28 W03 条件与并行

- `HH112-ux/phase3-w03` 从 `dea48c0` 在本区承接 `e2ecbd1` 及 W01/W02 集成工作树。V23 新增图定义和节点检查点，分阶段条件选路、并行汇合、共享预留上限、取消传播、恢复、审计及共用 2D 画布已完成。见 [契约](w03-contract.md) 与 [复演、JAR 摘要及截图](phase3/w03/README.md)。
- 2026-12-28 本地空库与 V22 升级通过两路选路、并行入队、单支输出失败/超时/取消、父级超时/取消、预算回滚、四客户端防重、跨租户隔离和 JVM 重启账本复核。9 项 Maven、94 项 Python、P02 快照、W02 V21 升级、W01 模拟/实连与 W03 桌面/触控冒烟通过。自启服务和临时身份已清理。
- 图内限每分支一个能力步骤，审批保留在 W02。未验真实 OCR、实际供应商与账单、真机、生产升级回退及全量容器回归。下一步由集成区按 W03 文件清单复核并集中回归，本区不提交、推送、合并或部署。

## 2026-12-28 三期本地整合 · 自由画布

- `HH112-ux/phase3-integration` 基线 `e2ecbd1`。[复演、十五张实连截图与边界](phase3/README.md)。同步 W01 25 项，W02 20 项与 JAR 摘要未变。代理 4/4、独立夹具和 18101 → 18383 通过，覆盖节点拖动、缩放平移、四条连线增删、配置面板、拓扑与映射拦截、布局刷新和移动触控模拟。
- v1 `ecb2a044-eb13-4f79-b636-3c88ada1dd92` 刷新续审、重复批准仅一条批准审计和两个子任务，订单 A12345 与模拟未发送草稿一致，费用未知。v2 拒绝、取消各仅提取。两个服务已停，身份已清理，67 项变更与截图 OCR 敏感扫描无发现。
- 后端撤权和超时沿用前期空库及 V21 升级证据，容器回归 287 通过、6 跳过，本轮未重跑。未验真机、真实身份、模型、账单或外发。下一步供本地体验，分支和并行编排留待后续。未提交、推送、合并、发布或部署。

## 2026-12-28 三期 W01 自由画布

- `HH112-ux/phase3-w01`，基线 `e2ecbd1`。本期仅升级 W01 编辑器，采用自由二维定位和端口连线，发布与执行仍限定为 W02 提取、具名审批、草稿顺序。多节点、条件分支及并行 DAG 留待后续。禁止提交、推送、合并、部署。
- 未提交工作区通过代理 4/4、离线 Chrome 夹具与 W02 18082 实连。覆盖拖动与布局恢复、平移缩放、连线增删、断链/环/顺序/映射拦截和 390 × 844 触控模拟。v1 `e0be57c8-c410-420f-a801-2fbaf973721c` 刷新续审、重复批准仅一条批准审计、两个子任务，v2 拒绝/取消各一个。自启 18101、18082 已停，临时身份文件已清理。[复演与十五张实连截图](phase3/w01/README.md)。
- 布局、审批备注与草稿只保留在当前页签。真机、实际身份及账单、发布全量未验。18383 模拟草稿复验见本页整合记录。

## 2026-12-28 三期本地整合 · 画布升级前

- `HH112-ux/phase3-integration` 曾按 W01 19 项快照通过 18383 草稿、F01 与 F02 回放，批准编号 `b7ae9b5c-7f59-40b7-806c-2348c91e2ba4`。已清理中断遗留的本区临时库并复测 Ctrl+C 退出。当前截图已更新为自由画布。
- JDK 25 与 PostgreSQL 16 空库、V21 升级库复演通过。临时 PostgreSQL 18.6 容器验证完成，实例已清理，默认实例保持关闭。OpenAPI 对比基线通过 72 个操作。

## 2026-12-27 三期 W01 后台本地测试

- `HH112-ux/phase3-w01`，HEAD 与 `v0.4.0-beta.2` 均为 `e2ecbd1`，工作区未提交。开发后台按开关提供订单编排、输入校验、版本发布、断点、取消、具名决定与子任务审计。[当前复演与整合清单](phase3/w01/README.md)。
- 代理 4/4、独立浏览器夹具和 W02 18082 实连桌面与移动视口通过。联调期间同一代理在 120 秒身份轮换前后均通过角色探针。调整模拟用量标识和可选草稿断言后另启空库复跑，v1 `dd1b8b1f-7df8-471a-813b-1b22783d8ffa` 重发同键及重复批准仅两次派发、一条批准审计，v2 拒绝与取消各一项子任务。验证了 400、403、409、422、两份 2020-12 schema 与未知费用。自启 18101 和 18082 已关闭，临时身份文件已清除。
- 原桩只回显订单号。无真实身份、账单、外发或真机触摸验收，未运行全量发布测试。18383 模拟草稿整链见本页整合记录。

## 2026-12-27 v0.4.0-beta.2 预发布候选

- `HH112-ux/release-v040-beta2` 从 `7a8db80` 承接二期，核对全部 68 项增量摘要，仅保留公开代码、测试与复演说明。已按新版本更新契约、构建入口与 198 个依赖组件的合规文件。
- 仅用于[四项合成复演](phase2/README.md)。真实身份、模型效果、费用和生产部署未验。下一步在独立检出复验最终提交，测试结果与附件摘要随预发布记录提供。主线、稳定版和前一预发布保持不变。

## 2026-12-27 v0.4.0-beta.1 预发布候选

- 专用分支 `HH112-ux/release-v040-beta1` 基于 `dea48c0`，仅面向同库合成演示。合并后的文件选择见[代码来源对照](integration-map.tsv)，复演命令、17 项范围与限制见[预发布说明](beta.md)。
- 候选组装期间在 JDK 25 与隔离 PostgreSQL 18.6 上通过 281 项 Java 测试。在本机 PostgreSQL 16 验证开发桩整链、独立测试 JWT 新应用入口、45 个合成样本及续审，Python 契约测试 90 项通过。改为直接读取本仓库源码和本地构建包，无需外部工作区。已重新生成 Maven 合规文件。旧版镜像或合规证据不覆盖本次候选。
- 下一步按最终提交在独立检出集中验证并将结果与摘要绑定到预发布记录。跨库复用禁用，真实环境、存量迁移、物理删除与全链 JWT 未验。主线和正式版保持不变。

## 2026-12-22 v0.2.0 与 v0.3.0 开源正式发布

- **v0.2.0 已补发**：`v0.2` 阶段此前只合入 `main` 而没有正式标签。2026-12-22 基于 v0.2 合并基线 `7a07d78` 创建 `codex/v0.2-release`，仅将 `pom.xml` 从 `0.1.0-SNAPSHOT` 确定为 `0.2.0`、同步发布文档和合规清单，应用代码保持已验证的 `0f3f319`。发布提交 `17426538dd45df85d76a5d3b911d1691995c12ad`，已推送标签 `v0.2.0` 并创建 GitHub Release。JDK 25 与隔离 PostgreSQL 18.6 上 78 项测试通过（0 失败、0 错误、0 跳过），190 个 Maven 组件的 SBOM/许可证清单可逐字节复现，JAR SHA-256 为 `ff8883593dcf8773cf2ba29cf4440cce86adea01eb9f636015f93eead08e8676`。
- **v0.3.0 已正式发布**：2026-12-22 将 `codex/v0.3-rc2-integration` 合入 `main`，创建带注释标签 `v0.3.0` 并发布 GitHub Release。发布以开源源码与 GitHub Release 为范围，提供源码归档、`ai-capability-platform-0.3.0.jar`、SBOM、许可证清单与漏洞扫描报告；未推送官方容器镜像，也未执行正式 KMS/HSM 或 Sigstore keyless 签名。
- **v0.3.0 验证绑定**：正式发布提交只更新发布文档、验证记录与演练脚本，不修改 `pom.xml`、`src/main` 或 `Dockerfile`，应用代码与 RC2 被测提交 `e69e052df24dd71ab69b1772ff5bf20c92c6031a` 一致。最终提交上复跑 152 项 Maven 测试（0 失败、0 错误、0 跳过）、81 项 Python 契约测试、许可证/SBOM 一致性检查、42 条 Prometheus 规则校验与 5 种 Compose 渲染；远端 CI 与 GitHub Release 保留对应记录。RC2 本地候选镜像 `sha256:a9d83141b97e8b067679079540fb5ab305979e1a6676830f2ddf7195492d1708` 上的隔离演练、稳定性、供应链扫描和本地 Cosign 验签证据继续归档在 [docs/compliance/rc2](compliance/rc2/README.md) 与 [RC2 发布说明](production-readiness/rc2-candidate.md)。
- **发布后边界**：平台侧已交付通用代码、默认安全配置、部署模板、预检工具、自动化测试和本地隔离证据；P1 至 P8 中依赖具体部署环境的项目由部署方自验。后续功能和版本从 `main` 开独立分支，正式发布提交与标签保持不可变。

## 2026-12-22 定位修订：开源通用 AI 能力平台（发布前记录）

- 用户明确并确认项目定位为**开源通用 AI 能力平台**。平台侧负责通用代码、安全默认配置、部署模板、预检工具、自动化测试、供应链清单、本地隔离演练与清晰的部署文档。
- P1 至 P8 中依赖具体部署环境的项目（目标 IdP、授权标注语料与真实账单、目标规格容量与长稳、目标 Prometheus/Alertmanager 与值班渠道、异地对象存储/KMS/HSM/对象锁与 RPO/RTO、目标内核与恶意样本/特征库刷新、目标部署清单与秘密管理、生产注册表与正式生产签名）属于**部署方自验责任**，不再作为开源平台发布候选的阻塞项；平台不虚构目标环境证据，也不把本地合成演练标记为部署方生产验收。
- 发布前结论：RC2 集成候选工程就绪，详见下方记录与 [RC2 开源发布候选与部署自验说明](production-readiness/rc2-candidate.md)；当时尚未执行合并、标签或 GitHub Release，正式发布记录见本页顶部。
- 开源发布签名方式由维护者选择；仓库内 Cosign 记录为一次性本地验签演练，`v0.3.0` 未发布官方签名容器镜像。部署方如需正式生产准入，可按自身制度使用 `dev/check-rc2-release-gate.py`、`target-verification.md` 与目标签名策略完成自验。

## 2026-12-22 RC2 统一集成候选

- `codex/v0.3-rc2-integration` 从 `codex/v0.3-candidate`（`37878e4ef2be34b92ac26e1a5919664c7d39f0fc`）建立，按顺序 `--no-ff` 合并 `codex/v0.3-idp-sync`（`ed630e85d133`）、`codex/v0.3-soak-ops`（`462ba82457bd`）、`codex/v0.3-target-preflight`（`e5aa8ebf56a5`）与 `codex/v0.3-rc2-release-gate`（`b91ec80827c0`），统一集成 HEAD 为 `e69e052df24dd71ab69b1772ff5bf20c92c6031a`，唯一冲突为 `docs/progress.md` 章节顺序并已保留全部记录。相对 RC1 基线涉及 38 个文件、新增 6573 行、删除 82 行。
- 统一复验（被测提交 `e69e052`）：JDK 25 与隔离 PostgreSQL 18.6 上 `./mvnw -B -ntp clean verify` 152 项通过，零失败、零错误、零跳过，耗时 45.656 秒；Python 契约测试 81 项通过（含集成修复新增的迁移版本断言测试）；Prometheus 2.55.1 `promtool check rules` 校验 42 条规则通过（30 条告警、12 条记录规则）；五种 Compose 组合渲染通过；`git diff --check` 无空白错误。
- 统一候选镜像 `ai-capability-platform:0.3.0-rc2-e69e052`，本地镜像 ID 与单平台 manifest digest `sha256:a9d83141b97e8b067679079540fb5ab305979e1a6676830f2ddf7195492d1708`，架构 `arm64`，OCI revision 标签 `e69e052df24dd71ab69b1772ff5bf20c92c6031a`。容器运行核查：`uid=10001 gid=10001`，`/app/application.jar` 可读，`/app` 不可写。宿主全量验收 JAR SHA-256 `37a747855c415d7dec91fc4182a3e4b8e6131b0fba640022ee09736586511c09`，镜像内 JAR SHA-256 `ee6bc2bcbda5d8764ad737216493ccc40840f338cc66d3e3f5cacca001399b09`，521 个归档条目的内容、CRC 与大小一致。
- 候选镜像供应链证据存于 [docs/compliance/rc2](compliance/rc2/README.md)，RC1 产物未被覆盖。镜像 SBOM 为 247 个组件、246 个已声明、0 个未知、1 个不适用，135 个运行时内嵌 Maven JAR 与 Maven SBOM 哈希一致，重复生成逐字节一致（`sbom.cdx.json` SHA-256 `fd6e293c70cf30bcb8a4b46eb9f228f03fa879c6e777ac9f2c0839d59c2377ac`，`image-licenses.json` SHA-256 `a5e4d88b260e1229fefefe011930c08d09b46fa38403eb3316a568903fad6e20`）。新鲜漏洞扫描于 `2026-12-22T04:00:02Z` 完成，Trivy `0.76.2`、漏洞库更新于 `2026-12-22T01:12:17Z`：48 项（25 个唯一 CVE），0 CRITICAL、0 HIGH、43 MEDIUM、5 LOW，可修复 0、未修复 48，全部为 Ubuntu 24.04 基础包 `affected` 项，Java 目标 0 项，门禁 `PASS`（`vulnerabilities.json` SHA-256 `3901069eeda49c88802183ba654b541b6645353d2896803b14c9e0029d53c3bc`）。未执行正式 KMS/HSM 签名或生产注册表发布。
- 证据提交 `26e3d1c` 与 `6fc3856` 已推送，GitHub Actions `CI` run `50968356848` 与 run `50968826010` 在远端通过全量 `clean verify` 与许可证/SBOM 检查，首轮 job 耗时 1 分 28 秒，另有两项非阻塞的 actions Node.js 20 与 `setup-java` v4 弃用提示。
- 在 RC2 候选镜像上完成本地隔离演练复验并归档于 [evidence/rc2](production-readiness/evidence/rc2/drills.md)：解析隔离、seccomp 与内核 AppArmor（profile 已卸载）、压缩炸弹/条目/文本上限与槽位耗尽、真实 ClamAV 1.5.5 特征库 28218 正向与过期 28210 负向 503 零写入、Worker SIGTERM 排空 15.3 秒、逻辑备份恢复（223843 字节，V1–V16，V15 撤权 403）、定时加密备份与异地上传握手、WAL/PITR（50316 KiB 基础备份，7 个 WAL 文件 98312 KiB，V1–V16 保留）、42 条规则与隔离 Alertmanager 0.27.0 路由、回环注册表摘要推送与 Cosign v3.1.7 正反向验签（`validationOnly: true`，非正式签名）均通过。
- 候选镜像重跑 60 秒 4 客户端与 2/4/6 三档各 15 秒稳定性和故障注入演练均 PASS、零错误、资源已清理：60 秒 accept 1108 次 P95 22.866 ms、dispatch P95 58.947 ms、接管 40.409 ms；三档总体 accept 792 次 P95 25.412 ms、dispatch P95 89.689 ms。报告 `stability.json` SHA-256 分别为 `e457425f30b239bbf6f00e8640939eef744ed5ab7e22f265f8d4bd52c5b8937c` 与 `b3c02480d1730c8b5fbc8bbd32d3df92f236408c2181b61a3c6ac33ce459865b`，详见 [RC2 隔离演练摘要](production-readiness/evidence/rc2/drills.md) 与 [RC2 签名演练](production-readiness/rc2-signature.md)。
- 集成复验发现 `dev/check-stability.py` 仍硬编码 Flyway 最高版本 15，与合并后的 V16 冲突，首次复跑在 `startup/flyway` 失败并清理资源。已在 `d883e75` 改为按迁移目录动态校验连续版本并断言数据库应用到最高版本，新增契约测试；同时修正报告标题中的 RC1 字样。该修复不改变应用代码、镜像摘要或既有报告；修复后全部 Python 契约测试 81 项通过。
- 补强恢复演练覆盖 V16：`dev/check-backup-restore.py` 与 `dev/check-pitr.py` 新增 IDP 事件行（`event_id`、`source_sequence`、`event_fingerprint`）、唯一索引 `platform_subject_access_idp_event`、有效决定索引 `platform_subject_access_effective` 与 3 条事件约束的恢复前后核对。重跑通过：逻辑归档 223913 字节，PITR 基础备份 50356 KiB（0.36 秒）、提升 0.69 秒、WAL 推进至 `000000010000000000000007`（8 个文件，114696 KiB），恢复点前 V15 撤权与 V16 事件元数据保留、恢复点后写入排除。
- 隔离演练仍仅代表本地 2 CPU 合成环境，恢复点后的身份决定对账尚未在目标环境验证；本地 Cosign 使用一次性密钥且透明日志与时间戳阈值为零。上述结果不替代 P1 至 P8 目标环境实测、正式签名或发布授权。
- 发布前结论（按开源通用平台定位）：RC2 平台侧开源发布候选 **GO**；目标 IdP、授权语料与真实账单、目标容量长稳、目标监控值班、异地存储/KMS、目标内核与部署配置等 P1 至 P8 环境项转为部署方自验责任，平台不将其标记为已完成的生产证据。后续已按本页顶部记录发布 `v0.2.0` 与 `v0.3.0`；部署方按 [RC2 开源发布候选与部署自验说明](production-readiness/rc2-candidate.md) 与 `target-verification.md` 在自身环境验收。未读取或写入真实凭据。

## 2026-12-22 RC2 IdP 撤权同步

- `codex/v0.3-idp-sync` 从 `codex/v0.3-candidate` 建立，新增签名 Webhook 撤权连接器（`aaef13061085`）：`POST /api/v1/integrations/idp/revocation-events` 仅接受活动或上一轮密钥签名的 HMAC-SHA256 事件，校验时间戳防重放窗口、事件年龄、字段约束、应用存在性及原始请求体摘要；连接器关闭时 fail-closed。签名密钥仅由 `PLATFORM_IDP_SYNC_*` 运行时注入，配置对象与错误信息不回显秘密。
- V16 为 V15 追加表增加 `event_id`、`source_sequence`、`event_fingerprint`、`received_at` 与事件唯一索引，保留强制 RLS 和运行账号最小权限。成功事件在同一事务写入决定与 `SUBJECT_ACCESS_REVOKED`/`SUBJECT_ACCESS_RESTORED` 审计；重复事件幂等返回，同标识不同内容返回 409，乱序旧事件仅留审计，最新决定按发生时间、序号和本地决定顺序确定。
- 在 JDK 25 与隔离 PostgreSQL 18.6 上执行 `./mvnw -B -ntp clean verify`，151 项全部通过，零失败、零错误、零跳过；其中属性测试 3 项、JWT/IdP 集成专项 18 项，定向合计 21 项。专项验证了有效、重复、冲突、乱序、上一轮密钥、错误签名、过期时间戳、超龄事件、未知应用、API 403、SSE 断流、Worker 阻断、恢复后旧令牌与旧任务失效以及新令牌可继续提交。完整契约与边界见 [IdP 撤权同步](production-readiness/idp-sync.md)。
- 未验证范围：真实目标 IdP 的协议对接、密钥托管与轮换周期、时钟同步、真实传播时延和值班告警路由。本地模拟 IdP 结果不作为目标环境证据，P1 保持打开；未修改 `main`、未发布。

## 2026-12-22 RC2 可观测性与分档长稳

- `codex/v0.3-soak-ops` 从 `codex/v0.3-candidate` 建立，代码提交 `afa09ed5a1aa` 为 HTTP、模型调用、解析和扫描四个 Timer 启用低基数可配置直方图桶，桶边界由 `PLATFORM_HTTP_HISTOGRAM_BUCKETS`、`PLATFORM_MODEL_HISTOGRAM_BUCKETS`、`PLATFORM_PARSER_HISTOGRAM_BUCKETS`、`PLATFORM_SCAN_HISTOGRAM_BUCKETS` 控制，并经 `application.yml`、Compose API/Worker 与 `.env.example` 传播。`RuntimeOperationalMetricsIntegrationTest` 在真实 `/actuator/prometheus` 输出上核对桶序列与禁止的高基数标签。
- Prometheus 规则扩充至 42 条（30 条告警、12 条记录规则），12 条记录规则按 5 分钟窗口计算 HTTP、模型、解析和扫描成功耗时的 P50/P95/P99，新增 6 条分位数告警并移除旧的 HTTP 平均延迟告警。Prometheus 2.55.1 `promtool check rules` 通过。
- `dev/check-stability.py` 扩展为可配置多档负载（`--stages clients:seconds`，最多 12 档），输出顶层 `stages` 分档统计、`recovery` 六条恢复时间与 `prometheusSnapshots`；目标 Prometheus 采集仅允许 HTTPS 或 `127.0.0.1` 回环 HTTP、私有令牌文件、无重定向与白名单查询。新增 `dev/report-soak-slo.py` 与策略样例，对分类、干净提交、镜像摘要、UTC 时间、元数据、阶段分母、快照和阈值失败关闭，并固定声明不授予生产发布权。
- 验证：Python 契约测试 30 项通过；JDK 25 与隔离 PostgreSQL 18.6 上 `./mvnw -B -ntp clean verify` 146 项通过，零失败、零错误、零跳过。
- 未验证范围：目标规格容量、长稳与容量拐点、目标 Prometheus/Alertmanager 实际接入、真实值班触发、去重、静默和升级演练、SSE 时延与真实模型长尾。本地合成演练结果不作为目标环境证据，P3 与 P4 保持打开；未修改 `main`、未发布。

## 2026-12-22 RC2 目标环境预检

- `codex/v0.3-target-preflight` 从 `codex/v0.3-candidate` 建立，新增无密预检工具 `dev/check-target-preflight.py`、目标环境描述模板 `dev/fixtures/target-environment.example.json` 和 `dev/test_check_target_preflight.py`。
- `manifest` 子命令校验计算规格、PostgreSQL 18.6/pgvector 0.8.4、连接预算、磁盘与增长余量、网络 TLS/入口 CIDR/默认拒绝出站/时钟偏差、DeepSeek 与本地 Ollama 端点及费率/出站授权/语料授权、IdP 签名撤权与传播预算、Prometheus 直方图与 Alertmanager 值班参数、KMS/HSM 与异地对象锁/RPO/RTO、秘密绑定与轮换；任一弱项或缺失失败关闭。清单包含明文秘密字段或密钥形态字符串时拒绝且不回显原值。
- `config` 子命令镜像 `ProductionConfigurationValidator` 与属性范围约束，提前拒绝弱生产配置；`--secret-file` 与 `--log-file` 检查私有文件权限、缺失/占位秘密和日志泄露，只输出绑定名与配置键，不输出值。`manifest` 同时生成不含秘密值的参考部署清单 `deployment-plan.json` 与连接预算。
- 验证：Python 契约测试 24 项全部通过；模板默认分类为 `example_template`，未经替换直接运行会被拒绝。详细字段与边界见 [目标环境预检与参考部署清单](production-readiness/target-preflight.md)。
- 未验证范围：工具仅做离线清单参数与生产配置校验，不执行目标网络主动探测，不替代 P1 至 P8 目标实测和具名负责人结论；目标 IdP、模型账单、容量长稳、告警值班、异地灾备与正式签名仍待目标输入。未修改 `main`、未发布。

## 2026-12-22 RC2 统一证据门禁与正式签名策略

- `codex/v0.3-rc2-release-gate` 从 `codex/v0.3-candidate` 建立，新增 `dev/check-rc2-release-gate.py`、五个示例夹具与 `dev/test_check_rc2_release_gate.py`。
- `gate` 子命令校验 P1 至 P8 恰好齐全且报告哈希匹配，八份报告绑定同一 40 位提交、OCI 摘要、JAR SHA-256 与配置版本，核对 UTC 时间、具名负责人/复核人、非负向结论、检查项全部通过与风险状态；交叉核对报告风险接受引用与残留风险批准。SBOM、许可证、漏洞扫描、风险策略/接受、签名策略/签名引用均校验相对路径边界与文件哈希，缺失或冲突失败关闭。
- `risks` 子命令要求扫描绑定统一候选、数据库与扫描足够新鲜、计数与发现一致、无 CRITICAL/HIGH 或未知严重级别，每个 MEDIUM/LOW 发现必须有书面接受：负责人与复核人不同、理由、补偿控制、批准引用、接受窗口与到期时间、范围包含镜像摘要与提交、扫描哈希一致。`signing` 子命令要求不可变摘要注册表引用、硬件 KMS/HSM 提供方与强算法、Rekor 或经批准离线透明度策略、载荷摘要匹配、正向验签成功且负向错误密钥验签失败、签名年龄与批准角色人数满足策略。
- 验证：分支 Python 契约测试 46 项全部通过（含新增 26 项）；所有输出固定 `productionReleaseAuthorized: false`，不合并、不创建标签、不发布。详细结构与失败条件见 [RC2 统一证据门禁](production-readiness/rc2-release-gate.md)。
- 未验证范围：尚无真实 RC2 目标证据、最终镜像新鲜扫描、生产注册表不可变摘要、正式 KMS/HSM 签名与透明日志条目；P1 至 P8 目标验收保持打开，生产发布仍为 NO-GO。未修改 `main`、未发布。
## RC1 统一验收

`codex/v0.3-candidate` 已从 `aa0d9de` 完成五条 RC1 工作流集成与统一复验。最终被测提交为 `6ad0dda2cbac7818660fb604e23c6e4ca0552e02`，统一镜像为 `ai-capability-platform:0.3.0-rc1-6ad0dda`，本地镜像 ID 为 `sha256:034d26ddf87d5a789acea3f48d356b57388c4a412b1da1441449cb4c29dae809`。宿主全量验收 JAR SHA-256 为 `c25358bd6b63a8853eb128418ea347fc858ee4b1f94c195174c6bfc964b114d5`，镜像内 JAR SHA-256 为 `0d79dff810d898b813b3afd5a63933347c8f7c08bd5ead5c4eb8eba2835e07e5`，两者 513 个归档条目的内容与元数据一致。证据提交 `84b2f7a` 已推送，GitHub Actions `CI` run `50957404730` 在远端通过全量验证与许可证/SBOM 检查，耗时 1 分 29 秒，另有两项非阻塞的 actions Node.js 24/`setup-java` 弃用提示。

阶段完成情况：

- 第一阶段：修复了超时配置校验冲突、重试与备用调用前在线撤权窗口、云端逐项费率与备用预算、API 与 Worker Compose 参数传递、V14/V15 存量迁移与恢复。统一复验又发现两种 clamd Compose 覆盖文件把 `PLATFORM_KNOWLEDGE_SCAN_MAXIMUM_SIGNATURE_AGE` 错写为 `PLATFORM_KNOWLEDGE_SCAN_MAXIMUMSIGNATUREAGE`，导致外部时效配置无法进入容器。现已在两个 Compose 文件、应用配置与回归测试中修复，并修正停机演练脚本的短租约环境变量名。`6ad0dda` 上 `./mvnw -B -ntp clean verify` 共 145 项通过，零失败、零错误、零跳过，Python 契约测试 20 项通过。五种 Compose 组合渲染通过。
- 第二阶段：统一镜像完成 60 秒、4 客户端混合负载与故障注入，全部请求零错误，受理 P95 28.363 ms，调度 P95 60.497 ms，接管 17.528 ms。六路同幂等键、模型 429/超时/fallback、解析器停机、连接池耗尽、数据库中断和 SIGKILL 租约接管均通过。Prometheus 2.55.1 校验 25 条规则，隔离 Alertmanager 0.27.0 将数据库连接超时路由到 critical、解析拒绝路由到 warning。结果只证明本地演练驱动和隔离路由，目标容量、长稳、SLO 阈值与真实值班渠道仍待验收。
- 第三阶段：统一镜像完成解析隔离、seccomp、AppArmor 4.0.1、压缩炸弹与资源耗尽、真实 ClamAV 1.5.5/特征库 28218 与 EICAR 复验，特征库年龄 72726 秒且低于 72 小时门槛。补充分支审计期间发现的刷新保护缺口：统一候选镜像复用过期特征库 28210 复验，干净上传返回 503、零写入且导出过期拒绝计数；断网且无缓存重建在 `freshclam` 阶段以退出码 11 失败，未产出失败标签，原镜像摘要不变。完成 222287 字节逻辑备份恢复、加密定时备份、异地上传器握手、WAL/PITR、pgvector 0.8.4、HNSW、文件哈希、ACL 与 V15 撤权恢复。临时 AppArmor profile 与演练资源均已清理。目标异地存储、KMS/HSM、对象锁、目标环境长期特征库刷新与轮换和目标内核组合仍待验收。
- 第四阶段：模型与身份目标验收工具、双模型报告比对工具及目标环境模板已就绪，离线与隔离专项通过。未执行真实目标 IdP、经授权标注语料上的 DeepSeek 与本地 Ollama 对照、真实账单对账或数据外发。P1 与 P2 保持打开。
- 第五阶段：统一镜像 SBOM 为 247 个组件、246 个已声明、0 个未知、1 个不适用。新鲜漏洞扫描于 `2026-12-22T02:44:43Z` 完成，0 CRITICAL、0 HIGH、43 MEDIUM、5 LOW，无上游修复版本。回环注册表不可变摘要推送、Cosign v3.1.7 签名、正反向验签和 OCI subject 校验通过。正式注册表不可变保留、生产 KMS/HSM 信任根、透明日志或批准策略、残留风险书面接受与明确发布授权未完成。

统一准入结论：受控内部联调与候选工程验收 **GO**，正式生产发布 **NO-GO**。P1 至 P8 的逐项负责人、提交、镜像摘要、测试报告、风险、未验证范围和结论见 [RC1 统一候选与生产预准入报告](production-readiness/rc1-candidate.md)。`main` 保持 `7a07d78`，未合并、未创建正式标签、未发布。

## RC1 权限复核

codex/v0.3-rc1-access 基于 f1e6a74。每次获得模型槽位后、发送前重新检查个人访问决定，Run 同时验证租约、取消状态与已有提交，评测检查恢复后的旧任务，本地选证还检查文档可见性。撤权阻止后续派发，已发出的请求保持待对账，可接收迟到回执。隔离 PostgreSQL 和受控模型传输下 clean verify 138 项通过，无跳过。目标 IdP 传播时延与已发出请求的上游处理仍需实测。

## RC1 存量迁移复核

在 codex/v0.3-rc1-integration 使用 PostgreSQL 18.6 + pgvector 执行 KnowledgeAnswerIntegrationTest，6 项通过。双应用 V10 存量数据经 V13、V14 升级，在 V15 索引创建时注入命名冲突，验证事务撤回、历史停在 V14、聚合函数可用。移除隔离夹具后应用升级成功。旧主线缺少撤权语义，禁止直接切回旧 Worker。生产规模的锁等待和实际流量切换仍待验证。

目标变化、阻塞与验收结果随开发更新。联调前以分支名、提交和验收记录为准。`v0.2.0` 与 `v0.3.0` 已发布，后续功能和版本从 `main` 开独立分支。

## v0.3 集成候选准入复核

基线 `7a07d78`，本地 `codex/v0.3-candidate` 的 `aa0d9de` 已包含五条功能分支。生产结论为 **NO-GO**，P1 至 P8 均未完成目标验收。未合入主线，未发布。

- 集中 `clean verify` 共 128 项，127 通过、1 错误、0 跳过。模型构造器先拒绝非法超时，生产校验测试第 189 行未进入预期断言。模型评测工具 8 项 Python 契约测试复核通过。
- P1/P2/P7 需验证退避后重试和备用模型调用前的在线撤权，逐个校验云端允许模型的有效费率，并补齐 Compose 双角色重试、备用模型和费率配置。目标 IdP、标注语料与真实账单待接入。
- P3/P4 已有队列和租约指标及 25 条规则，缺目标容量、长稳、故障注入、SLO 与值班路由记录。P5/P6 分支演练需在集成候选重跑，目标异地恢复、密钥托管、特征库刷新和目标内核组合待验收。
- P8 现有签名、扫描及镜像清单绑定 `edc62c7`。修复后须绑定新提交重跑全量、隔离演练与供应链验证，并按 P1 至 P8 记录负责人、报告、摘要和评审结论。正式发布须另获明确授权。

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
| v0.3 生产准入·运维 | codex/v0.3-operations | 基于 `main` 的 7a07d78。P7 生产配置失败保护与 P4 Worker 心跳、队列/租约指标、7 条新增告警规则完成；全量 97 项测试（49 项 PostgreSQL 集成、48 项单元与专项）与 V14 隔离备份恢复演练通过。目标 IdP、真实模型费用与质量、目标容量、告警路由和最终候选发布验收仍待完成 |
| v0.3 身份与权限 | codex/v0.3-idp-access | 基于 `main` 的 7a07d78。代码提交 46496cc 在 JDK 25 与隔离 PostgreSQL 18.6 上通过 84 项全量测试，身份与权限专项 15 项。交付 V15 追加式个人访问决定、管理 API 与审计、JWT `iat` 校验、SSE 断流，以及 Run、工作流、评测 Worker 在线复核。目标 IdP 与真实撤权事件传播待验收，P1 未关闭 |
| v0.3 模型质量与成本 | codex/v0.3-model-readiness | 基于 `7a07d78`。补齐有界重试/退避/截止时间、同供应商 fallback、按模型费率、估算用量和低基数指标；新增检索/问答/能力/账单对账评测工具与自动门槛，并校验来源、干净提交、用量类型与账单币种，支持本地确认零费用的空账单对账。目标语料、真实账单与目标容量仍待验收 |
| v0.3 数据安全加固 | codex/v0.3-data-security | 基于 `main` 的 `7a07d78`，加固提交 `b86e35a`。补齐加密定时备份、fail-closed WAL 归档与 PITR、pgvector 恢复、真实 clamd 1.5.5 特征库与 EICAR、容器/自定义 seccomp/真实 AppArmor、压缩炸弹和资源耗尽演练。本地全量 78 项测试与隔离演练通过；目标环境灾备、特征库刷新、内核组合和最终发布准入仍待验收 |
| v0.3 发布工程 | codex/v0.3-release-engineering | 基于 `main` 的 `7a07d78`。代码提交 `edc62c7` 确定为 `0.3.0`，固定基础镜像摘要与可复现归档时间戳，运行镜像切换 Ubuntu 24.04 并关闭 12 个未知许可证项。最终本地镜像 247 组件、246 已声明、0 未知；新鲜扫描 0 HIGH/CRITICAL、43 MEDIUM、5 LOW 无上游修复。78 项全量测试通过，完成本地回环注册表不可变摘要推送、Cosign 离线签名与正反向验签。正式注册表发布、生产签名信任根、残留风险接受与最终合并候选复验仍待完成 |
| v0.2.0 正式发布 | codex/v0.2-release | 2026-12-22 补发历史 v0.2 基线：发布提交 `1742653`，标签与 GitHub Release `v0.2.0`；版本元数据确定为 `0.2.0`，78 项测试与 190 组件合规检查通过 |
| v0.3.0 正式发布 | main / v0.3.0 | 2026-12-22 合并 RC2 集成并发布 GitHub Release：应用代码对应 `e69e052`，152 项 Maven、81 项 Python、42 条规则、5 种 Compose、本地隔离演练与供应链证据齐全；目标环境 P1 至 P8 由部署方自验 |

## 2026-12-21 v0.3 生产准入：运维工作流

- 在独立分支 `codex/v0.3-operations` 从 `main` 的 `7a07d78` 开发，未合并主线、未发布。新增 `PlatformDeploymentProperties`、`PlatformObservabilityProperties` 与 `ProductionConfigurationValidator`，设置 `PLATFORM_ENVIRONMENT=production` 后在 API 与 Worker 启动阶段统一拒绝开发身份、回环或非 HTTPS issuer/CORS、模型或向量桩、缺失云端凭据、OpenAI 非 HTTPS 端点、云端零费率、Ollama 云端模型、未启用 clamd、空解析器套接字、工具通配符、小于 4 的连接池、非法超时与不安全观测间隔；错误只引用配置键，不回显秘密。
- `PLATFORM_SECURITY_ALLOWED_ORIGINS` 支持默认本地来源、显式空列表（仅服务端调用）和规范化去重；生产模式只接受空列表或非回环 HTTPS 来源。Compose 主配置与 parser/clamd 覆盖配置补齐 API、Worker 共享配置传播并通过 `docker compose config -q`。
- V14 新增 `platform_worker_heartbeats` 与 `platform_runtime_work_metrics()`、`platform_runtime_worker_metrics(integer)`。聚合函数由迁移角色拥有、固定 `search_path`、撤销 `PUBLIC` 执行权，只返回三类任务的固定状态计数、最老年龄、过期租约和三类 Worker 活跃/心跳年龄，不返回租户、应用或任务标识。三类 Worker 注册心跳并在排空后注销；写入与清理分别使用显式事务，清理失败不回滚有效心跳。
- API 新增 `RuntimeOperationalMetrics`，启动即刷新并持续导出 `platform_work_backlog`、`platform_work_oldest_age_seconds`、`platform_work_expired_leases`、`platform_worker_active`、`platform_worker_heartbeat_age_seconds`、`platform_work_metrics_up` 与 `platform_work_metrics_age_seconds`。刷新失败保留上次快照并置 `up=0`，恢复后自动转回 1。
- Prometheus 告警增至 21 条，新增聚合导出失败/停滞、Worker 缺失/心跳超时、队列积压、最老任务停滞和过期租约规则；跨 API 副本使用 `max by` 避免重复抓取放大全局计数。Prometheus 2.55.1 `promtool check rules` 通过。
- 验证：JDK 25、Colima PostgreSQL 18.6 隔离容器运行 `./mvnw -B -ntp clean verify`，97 项测试全部通过，其中 49 项 Testcontainers 集成测试、48 项单元与专项测试，零失败、零错误、零跳过。新增 `RuntimeOperationalMetricsIntegrationTest` 核对 V14 迁移、跨租户聚合、RLS 隐藏明细、函数权限、心跳写入/失联/注销/保留期清理、Micrometer Gauge 和真实 `/actuator/prometheus` 输出。`dev/check-backup-restore.py` 在当前分支通过，216139 字节自定义归档恢复至全新 PostgreSQL 18.6 后，V1 至 V14 历史、所有权、ACL、原件、向量与检索一致，恢复 API 导出 `platform_work_metrics_up 1`。完整证据与边界见[v0.3 运维生产准入证据](production-readiness/operations.md)。
- 未验证范围：目标 IdP issue、受众与撤权传播；真实模型质量、限额和费用账单对账；目标规格容量、长稳与故障注入；目标告警平台路由、值班触发与阈值校准；从存量规模升级或恢复 V14 的锁与耗时；定时备份、WAL/PITR、异地副本、恢复后实际 Worker 心跳判活和内核级文件隔离。上述项目仍阻止正式生产发布，真实模型和 IdP 凭据未读取。

## 2026-12-21 变更与证据

- v0.3 身份与权限阶段以 `7a07d78` 为基线在 `codex/v0.3-idp-access` 独立开发。V15 新增 `platform_subject_access_decisions` 追加表，启用并强制 PostgreSQL 行级安全，运行账号仅可查询和插入。新增 `platform.access.manage` 权限下的个人撤权/恢复接口与 `SUBJECT_ACCESS_REVOKED`、`SUBJECT_ACCESS_RESTORED` 审计事件。JWT 现在要求有效 `iat`，API 403、SSE 断流和恢复后旧凭据/旧任务隔离均接入最新访问决定。
- Worker 在线复核覆盖 Run 模型提交前、工作流创建审批提案或提交子 Run 前、评测每次模型调用前。撤权后对应任务以 `SUBJECT_ACCESS_REVOKED` 结束。恢复后，恢复前创建的排队任务以 `SUBJECT_ACCESS_STALE` 结束，不重新激活。已领取 Run 的未提交尝试标为 `INTERRUPTED` 并释放预算。已经发出的外部调用仍无法撤回，且目标 IdP 的事件同步适配器、真实传播时延、密钥缓存周期和生产时钟条件尚未验收。
- 身份权限专项 `JwtIsolationIntegrationTest` 15 项通过，覆盖签名、受众、过期时间、`iat` 缺失/超前/倒置、公钥轮换、租户与应用停用、个人撤权 API/SSE/审计、恢复后旧令牌与旧任务、审批人撤权、跨租户/应用隔离、工作流审批与子 Run 入口复核以及评测 Worker 复核。被测代码提交 `46496cc` 执行 `./mvnw -B -ntp clean verify`，84 项全部通过，零失败、零错误、零跳过。尚未连接真实 IdP，也未执行生产环境流量验证。完整准入清单记录在[身份、权限与在线撤权](production-readiness/identity-access.md)，P1 继续保持打开。
- v0.3 模型质量与成本工作流从 `7a07d78` 独立分支推进。关闭 SDK 内部重试，由 `ModelCallExecutor` 统一执行 0–3 次有界重试、指数退避、`Retry-After`、整体截止时间与按上游请求申请的并发槽，退避期间释放槽位；仅重试 408、425、429、5xx、超时和 I/O，永久错误及工具/审批等副作用动作不重试。`Retry-After` 秒数与 HTTP 日期统一封顶一天，避免异常响应头造成时长溢出。主模型耗尽后可显式使用同一供应商 allowlist 内的本地/云端 fallback，并保留一次逻辑 Attempt 提交标记。运行 `usage` 新增请求模型、实际模型、尝试/失败次数、fallback/degraded、failureCodes、pricingConfigured 和 providerRequestId；失败尝试、缺失 token 或缺少价格均标记 `estimated=true`。
- 计费改为支持全局回退与按模型输入/输出费率，格式为 `model=inputRate/outputRate;...`，显式 `0/0` 表示已确认免费，模型名可包含冒号；绑定预留取文本/提取模型中的最高已配置费率。新增 `platform.model.*` 调用、耗时、token、费用、重试、fallback、容量拒绝和可用并发指标，标签不含租户、用户、Run、请求标识、提示词或正文。
- 新增 `dev/check-model-readiness.py`，支持 JSON/JSONL 目标语料，聚合词项/混合检索 Recall@K、MRR、空结果率与 P50/P95/P99，带引用问答的覆盖/精确率/拒答/UTF-16 摘录完整性、UUID 与索引代次稳定性，结构化字段与原文依据，以及 Run token、估算费用、重试、降级和供应商账单对账。只有 `target` 语料同时具备非空来源与负责人声明、门槛、干净 Git 提交、零执行错误、稳定索引、严格用量类型、显式账单币种和完整对账时自动门槛才通过；本地 Ollama 仅在精确模型费率为 `0/0`、费用与用量均为确认零值时允许用同币种空账单声明对账。报告始终禁止将其视为生产发布授权。合成夹具 `dev/fixtures/model-readiness-smoke.json` 明确不属于目标验收。
- 模型专项自动化覆盖重试状态分类、`Retry-After`、指数退避上限、整体 deadline、槽位释放、并发占满、中断、永久错误不 fallback、显式 fallback、缺失/未知/免费价格、估算标记、指标标签白名单、Spring 配置绑定和运行用量映射；Python 契约测试验证报告不包含令牌、查询、输入正文、回答或摘录，以及目标门槛在缺少账单、来源不合法、工作树不干净、账单缺少币种或引用标识无效时失败关闭。完整操作与目标验收清单见[模型质量、成本与可靠性准入证据](production-readiness/model-quality.md)。
- 模型质量与成本候选代码提交 `de503aff841062507a8598092d7c4b5a82a6ec2c` 经 JDK 25 与 Colima 隔离 PostgreSQL 运行 `./mvnw -B -ntp clean verify`，103 项测试全部通过（零失败、零错误、零跳过），生成 `ai-capability-platform-0.1.0-SNAPSHOT.jar` 的 SHA-256 为 `d0b0715f550177051862fdd407afc493e65bdf15af58f3c8fc82909a8d7007fa`；`dev/test_check_model_readiness.py` 8 项契约测试通过。该证据仅覆盖仓库实现与自动化测试，真实目标语料、DeepSeek/本地 Ollama 对照、真实账单、限流与容量仍需目标环境验收。
- 边界：本阶段未读取或写入任何真实密钥，也未声明完成目标语料、目标 DeepSeek/Ollama 质量对照、供应商账单逐笔核对、目标速率限制、容量或长稳验收。v0.2 两次合成模型调用仅证明协议互通；真实目标文档向云端模型发送前仍需数据外发授权。评测表的既有结构不包含 token/费用列，因此成本评测通过 Run API 收集；跨供应商 fallback 不在本阶段范围。
- v0.3 数据安全工作在独立分支 `codex/v0.3-data-security` 上完成，基线为 `main` 的 `7a07d78`，加固提交 `b86e35aa2574ce99bc22f76dda4abe1e9e6370ee`。本阶段未修改数据库迁移、未改动 `main`、未合并或发布正式版本。该分支只关闭 P5/P6 的仓库内加固与隔离演练部分，不把目标环境或最终发布候选尚未完成的证据计为通过。
- 全量验证在加固提交对应的最终工作树上使用 JDK 25、Colima Docker 和隔离 PostgreSQL 18.6 运行 `./mvnw -B -ntp clean verify`，78 项测试全部通过，零失败、零错误、零跳过。应用 JAR SHA-256 为 `8d5f0ebc2a0ab1eea6498d25c00cc85ea8b81226ace7e0bac59f86cee98d224f`。本地 API 演练镜像 `ai-capability-platform-api:v03-data-security` 为 Linux `arm64`，镜像 ID `sha256:f65caa84a465405d92a7b6bdaed0c8d364354fbc00f7cdbcfa9a442c0c89d12b`。
- 加密定时逻辑备份演练通过。真实 `pg_dump --format=custom`、OpenPGP AES-256、`0600` 加密对象与 `.sha256`/`.meta` 边车、异地上传器逐文件核对、异地上传失败时保留本地对象且不执行过期清理、缺失上传器 fail-closed、上传成功后按保留期清理均已验证。解密归档在全新 PostgreSQL 18.6 实例通过单事务恢复并保留 `bytea`。演练未读取 `.env`，标准和错误输出未暴露临时数据库口令或明文归档。
- 逻辑备份恢复演练通过。归档 207,196 字节，包含 Flyway V1 至 V13、文档修订、ACL、原件、索引代次、3 条向量和文件哈希。源库备份后删除文档并生成新修订，恢复库保持备份时点状态，源库保留后续变更；恢复后 Flyway 历史、表所有权、原件字节、嵌入、检索和受限文档隔离均一致。临时容器、网络、卷和候选镜像已清理。
- WAL/PITR 与 pgvector 恢复演练通过。隔离 PostgreSQL 18.6 + pgvector `0.8.4` 使用 `ops/backup/archive-wal.sh` 归档 WAL、时间线历史和备份历史标签文件，在 0.38 秒内完成 50,168 KiB 基础备份，恢复实例在 0.68 秒内提升，归档目录含 8 个文件、114,696 KiB。归档脚本覆盖原子硬链接提交、`0600` 权限、幂等重试、拒绝覆盖、缺少上传器失败保护、异地上传器参数握手和上传失败保留本地归档。恢复点前标记存在、恢复点后写入未进入恢复库，pgvector 扩展、HNSW 索引与实际近邻结果、文件字节/哈希和 ACL 一致。
- 真实 clamd 扫描演练通过。受限 `linux/amd64` 扫描镜像 `ai-capability-platform-clamd:local` 的镜像 ID 为 `sha256:1f64277b1402d0aced0ec9a684ad2eb2b886dff2df613159bcf6e94a1e40dfbf`，容器以 `100:10001` 运行，非 root、只读根文件系统、无网络、丢弃全部能力、禁用提权，限额 2 CPU、1536 MiB、256 PIDs，`/tmp` 为禁执行、禁提权、禁设备 tmpfs。真实 ClamAV `1.5.5`、特征库版本 `28210`（`bytecode.cvd`、`daily.cvd`、`main.cvd`）拒绝运行期构造的 EICAR；干净文件可入库检索，clamd 停机时返回 503 且无部分写入，重启后恢复，日志记录检测名称而不写入原始样本，扫描槽位与 `success`/`FILE_REJECTED`/`FILE_SCAN_UNAVAILABLE` 指标均导出。演练 CVD 文件时间为 2026-12-14，运行时出现超过 7 天提示，因此仅证明真实引擎与特征库接入，不证明目标环境特征库新鲜度或自动更新链路。
- 文件隔离与资源耗尽演练通过。解析容器保持非 root、只读根文件系统、丢弃全部能力、禁用提权、无网络、2 CPU、1024 MiB、128 PIDs 与 `noexec`/`nosuid`/`nodev` 临时目录，并启用自定义 seccomp。实测 seccomp 拒绝 AF_INET 套接字，Ubuntu 24.04 内核加载的 AppArmor 4.0.1 profile 拒绝未列入白名单的可执行文件。Markdown、DOCX、PDF 正常解析；16 MiB+1 解压展开 DOCX、2049 条目 DOCX 和 1,000,001 UTF-16 文本均返回 413 且无部分写入，API 健康保持 `UP`。并发突发产生 1 次成功与 7 次 `PARSER_BUSY`，恢复后槽位无泄漏，解析器停机返回 503、无写入、恢复后可检索。演练结束后已卸载 Colima 内核中的 AppArmor profile，未遗留临时容器、卷或网络。
- 运维与静态检查通过。`shellcheck`、`bash -n`、新增 Python 脚本编译、Markdown 相对链接、敏感信息与临时绝对路径扫描、`git diff --check` 均通过。Prometheus `promtool check rules` 校验 `ops/prometheus/alerts.yml` 通过，共 18 条规则。标准、解析器、AppArmor 和两种 clamd Compose 组合使用随机临时口令通过 `docker compose config -q`。systemd 单元在 Linux 虚拟机通过离线解析，除示例 `/opt` 路径尚未安装外无语法错误，未执行长期定时服务。Clamd 镜像构建缺少显式 `CLAMAV_BASE` 时会拒绝，基础镜像必须由流水线固定并持续刷新。
- 数据安全仍需目标环境验收。生产级 S3/对象存储、KMS 与解密私钥托管、对象锁、持续 `archive_command`、真实跨区域复制与经批准的 RPO/RTO，云端 PostgreSQL 差异，目标主机内核/容器运行时组合、真实恶意样本集与持续攻击测试，宿主或镜像流水线特征库刷新，生产告警路由与值班演练，以及最终发布候选全量验证、供应链证明和明确发布授权均未完成。生产结论仍为 **NO-GO**。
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

1. 保持已验证的 `main` 基线 `7a07d78` 不变，v0.3 各工作流在独立分支推进，阶段完成后分别提交、推送并核对远端。任何代码或配置变化都重新绑定提交和验证结果。
2. 在 `codex/v0.3-idp-access` 已完成的本地权限硬化基础上，补齐目标 IdP 参数、真实撤权事件同步和生产传播验收，关闭 P1。
3. 并行推进模型与检索目标标注评测、费用对账、限流与降级，关闭 P2；推进 Worker 队列与租约指标、生产配置失败保护、容量长稳与告警值班演练，关闭 P3、P4 和 P7。
4. 并行推进 WAL/PITR、异地加密备份与 pgvector 恢复，以及真实 clamd、恶意样本、seccomp/AppArmor 和资源耗尽验证，关闭 P5、P6。
5. 完成正式版本、新鲜漏洞扫描、镜像签名、不可变摘要和未知许可证项复核，关闭 P8。最终发布候选重新通过全量 `clean verify` 与隔离演练，经明确发布授权后再发布生产版本。

## RC1 集成与计费

基于 aa0d9de 的 codex/v0.3-rc1-integration 已修复构造阶段超时校验测试（f1e6a74），并在 183e0b532fef7f982d9b8d7cbebc3d349ca279d4 对应代码上以 JDK 25 与隔离 PostgreSQL 18.6 完成 clean verify，133 项全部通过，零跳过。生产校验要求每个允许的云端模型具有正输入和输出费率。按绑定中两种模型分别计算主请求、全部配置重试和不同备用模型的一次调用成本上界，取较高值并保留原有下限。Worker 拒绝币种变化或预留不足，回执与实际模型同事务持久化，避免后续失败丢失降级和估算信息。失败请求的真实费用仍需账单对账。

API 和 Worker 已传递模型配置。五种 Compose 组合首次复核中容器 clamd 覆盖文件遗漏 Worker 扫描配置，由安全分支修复后集中重跑。权限和演练分支、目标环境验收与正式发布均待完成。

## v0.3 RC1 安全与灾备复验

- 从集成提交 `aa0d9de` 建立 `codex/v0.3-rc1-security`，快进共享超时校验修复 `f1e6a74`。本阶段补齐 clamd 在线特征库时效保护、V13 至 V15 存量升级和恢复后撤权验证。复核发现旧扫描镜像日报版本 28210 已超时，PITR 脚本仍固定 V13。按过期拒绝和最新迁移路径重新验证，生产目标环境继续保持待验收。
- `ddc7413` 对应代码以 JDK 25、PostgreSQL 18.6 执行 `./mvnw -B -ntp clean verify`，131 项全部通过，零失败、零错误、零跳过。三个修改的演练脚本通过 Python 编译。分支隔离调试中，ClamAV 1.5.5 日库 28218 拒绝 EICAR，停机与过期库阻断上传且零写入，断网更新失败退出 11。逻辑恢复保留 V13 空间、V14 心跳、V15 强制 RLS、审计和撤权，撤权主体恢复库返回 403，已重新授权的源库返回 200。PITR 保留恢复点前撤权并排除之后的恢复授权，pgvector 0.8.4 近邻与 HNSW 校验通过。详见[扫描刷新](../ops/security/README.md)和[异地切换验收](operations/backup-restore.md)。最终候选须另跑全部演练，真实异地存储、KMS、长期刷新和生产 RPO/RTO 仍待验证。

## RC1 目标环境工具

codex/v0.3-rc1-readiness 从 aa0d9de 接入超时修复 f1e6a74，补齐只读身份探针、逐笔账单差额、供应商零价边界、私有令牌文件与禁止重定向、双模型同语料对照及[目标验收模板](production-readiness/target-verification.md)。13 项合成 Python 契约通过。待授权语料、真实目标 IdP 身份和账单，未向外部发送样本或读取真实密钥，P1 与 P2 仍打开。

## v0.3 RC1 稳定性演练

`codex/v0.3-rc1-stability` 从集成提交 `aa0d9de` 接续并快进到 `f1e6a74`。阶段目标是在独立临时栈内测量持续混合负载、双 Worker 竞争和故障恢复。使用合成数据和受控上游，保留目标环境容量、长稳和告警路由的验收门槛。

完成[稳定性驱动与故障演练](production-readiness/stability.md)，7 项契约测试通过。修复临时栈初始化与 Hikari 参数绑定后，调试镜像 `f1e6a74` 在 2 核 Docker 虚拟机执行 7 秒冒烟。113 个 Run、38 次上传、56 次检索、57 次问答和 62 次目录读取均成功，受理和调度 P95 分别为 75.232 与 60.631 ms。6 次同键提交只触发 1 次上游调用。429 与超时后降级、解析器停机、连接池耗尽、数据库中断和 SIGKILL 后租约接管全部通过，临时资源清理已核对。见[短测数据](production-readiness/evidence/stability-smoke/stability.md)。该结果只验证驱动。后续已在统一候选镜像上完成 60 秒、4 客户端复验，见[统一 RC1 实测](production-readiness/evidence/rc1/stability/stability.md)，生产容量及长稳仍待目标环境验收。

## RC1 签名演练工具

codex/v0.3-rc1-release 基于 e7ce773 增加[回环注册表与 Cosign 正反向验证](production-readiness/rc1-signature.md)。旧镜像 edc62c7 的摘要 2fb79904… 曾用于验证工具，后续已在统一候选镜像 `034d26dd...` 上重新完成摘要推送、Cosign v3.1.7 签名、正反向验签与附件主体核验，证据见 `docs/production-readiness/evidence/rc1/signature/`。生产信任根、透明日志和正式注册表均未验收。
