# Changelog

本项目遵循语义化版本记录公开发布。具体验证证据与未验证范围见[工程进度](docs/progress.md)和[发布工程准入证据](docs/production-readiness/release-engineering.md)。

## 0.4.0-beta.4 - 2026-12-28

- 在三期工作流与 Agent 基础上增加合成订单快照问数、PCM WAV 离线分段和 vLLM 命名部署路由。OpenAPI 共 79 个操作，沿用 V1–V24。
- 仅供隔离合成验证。试用暂停，真实模型与生产升级未验。详见[本地复演](docs/beta.md)。

## 0.4.0-beta.3 - 2026-12-28

- 增加工作流画布、按步骤授权与人工审批、条件分支和并行汇合，以及受白名单、预算与审批约束的离线多步骤 Agent。
- V22–V24 修改数据库结构。仅供隔离合成验证，试用暂停。回退时使用前一版本和迁移前快照，详见[本地复演](docs/beta.md)。

## 0.4.0-beta.2 - 2026-12-27

- 增加检索和引用对照、扫描件页内引用、离线路由模拟与提示词版本对比、复核和回滚演示。
- 仅供隔离空库和合成数据复演。macOS Vision 默认关闭，Linux 仅验证降级。见[复演与限制](docs/phase2/README.md)。

## 0.4.0-beta.1 - 2026-12-27

- 新增本地管理后台、应用启停、部署与绑定历史、候选评测、上传任务、授权看板与预算明细。
- 增加课程画像、三条文案候选、结构化流式事件及合成复核工具。修复损坏 PDF 任务未能落库失败状态的问题。
- 仅供隔离空库复演。禁止复用跨库绑定回执。见[验证步骤与边界](docs/beta.md)。


## [0.3.0] - 2026-12-22

### Added

- 多应用 AI 能力中台，包含能力发布、应用绑定、幂等 Run、预算账本、租约 Worker、流式事件、评测与工作流审批。
- 知识空间、文档修订与 ACL、文件上传、可选 clamd 扫描、混合检索、重排和带引用问答。
- 文件解析默认采用每文件独立子 JVM，并提供受限 Compose 解析服务配置。
- Prometheus 指标端点、存活与就绪探针，以及 Worker 停机排空和租约续租机制。
- 仓库基础文档、MIT 许可证、贡献与安全策略、问题与拉取请求模板、依赖更新配置和持续集成工作流。
- 可复现的 CycloneDX 1.6 SBOM、Maven 依赖许可证清单、第三方开源组件声明与合规一致性检查。
- Prometheus 告警规则、监控接入说明、发布与回滚手册、备份恢复手册和可重复执行的隔离演练脚本。
- 运行镜像级 CycloneDX SBOM 与镜像包许可证汇总，补充 Maven SBOM 之外的容器制品证明。
- 真实 Worker `SIGTERM` 长任务排空演练与 PostgreSQL 逻辑备份恢复演练。
- 生产环境配置失败保护，以及 Worker 心跳、任务积压、最老年龄、过期租约和聚合导出健康指标。
- OpenPGP AES-256 加密定时备份、校验边车、异地上传器握手、保留期清理和失败保护。
- fail-closed WAL 归档参考脚本、基础备份、时间点恢复与 pgvector HNSW/ACL/文件哈希恢复演练。
- 解析器自定义 seccomp、AppArmor 默认拒绝 profile、压缩炸弹与资源耗尽演练。
- 受限容器化 clamd、真实官方特征库和 EICAR 拒绝、fail-closed 停机恢复及文件扫描指标。
- 发布工程候选版本号 `0.3.0`，固定 Maven 与运行基础镜像摘要，并在运行镜像 OCI 标签中记录版本、提交、源码地址与 MIT 许可证。
- 镜像漏洞门禁脚本，刷新公开漏洞库后扫描精确本地镜像并输出归一化 JSON 报告。
- 本地回环注册表不可变摘要推送与 Cosign `v3.1.7` 离线签名、正反向验签证据。
- 统一 RC1 候选验收驱动，覆盖 60 秒混合负载、多 Worker 竞争与接管、幂等、模型 429/超时/fallback、解析器、连接池和数据库故障注入。
- 隔离 Prometheus 规则校验与 Alertmanager 路由演练，25 条规则通过语法验证，数据库连接超时与解析拒绝分别路由到 critical 与 warning。
- 目标 IdP 只读探针、模型目标语料评测与双模型报告比对工具，以及目标环境实测记录模板。
- RC2 集成新增签名 IdP 撤权 Webhook 与 V16 事件表、四类可配置延迟直方图桶、42 条 Prometheus 规则、分档长稳与 SLO 报告工具、无密目标环境预检工具和统一证据门禁。
- 新增 RC2 统一发布候选，完整整合身份撤权同步、可观测性与长稳、目标环境预检和发布门禁四条工作流。

### Security

- 租户与应用隔离、JWT 受众与有效期校验、运行期应用停用复核和文档读取权限检查。
- 上传文件大小、解析文本、压缩展开、协议长度与并发限制，以及解析子进程超时回收。
- JWT 模式下指标抓取使用独立 `platform.metrics.read` 作用域。
- `PLATFORM_ENVIRONMENT=production` 拒绝开发身份、离线桩、缺失凭据、弱端点和未隔离文件路径，错误不回显秘密。
- 解析容器启用默认拒绝 seccomp，并可叠加 Linux AppArmor；clamd 容器以非 root、无网络、只读根文件系统、丢弃全部能力和受限资源运行，构建时必须显式提供经批准的基础镜像。
- 备份与 WAL 归档默认拒绝缺少异地上传器的生产配置，不把数据库口令或密钥写入命令参数、日志或仓库。
- 运行基础镜像切换为 Ubuntu 24.04 的 `eclipse-temurin:25-jre-noble`，移除 Pebble 与 11 个内嵌 Go 模块，关闭 v0.2 遗留的 12 个未知许可证项。
- 运行阶段安装可用 Ubuntu 安全更新，消除预候选镜像中的 2 项 HIGH 与 9 项可修复 MEDIUM 漏洞。最终镜像仍有 43 项 MEDIUM、5 项 LOW 无上游修复版本，需安全负责人风险接受。
- 模型每次重试、退避和备用模型调用前重新检查个人访问决定、租约、取消状态与文档可见性，撤权后不再发起新的外部调用。
- 云端允许模型逐项要求正输入与正输出费率，备用模型预算覆盖主模型全部尝试及一次备用调用的最高上界，回执与实际模型同事务持久化。
- clamd 特征库最大年龄门槛接入 API 与 Worker 启动配置和 Compose 传递，过期或未来特征库拒绝上传。修复了两种 Compose 覆盖文件中时效环境变量拼写错误。

### Verification

- v0.3.0 基于 `codex/v0.3-rc2-integration`（被测应用代码 `e69e052df24dd71ab69b1772ff5bf20c92c6031a`，正式发布提交只更新发布文档与脚本）：JDK 25 与隔离 PostgreSQL 18.6 上 `./mvnw -B -ntp clean verify` 通过 152 项测试，零失败、零错误、零跳过；Python 契约测试 81 项通过；Prometheus 2.55.1 校验 42 条规则（30 条告警、12 条记录规则）；5 种 Compose 组合渲染通过。
- 候选镜像 `ai-capability-platform:0.3.0-rc2-e69e052` 的本地镜像 ID 与单平台 manifest digest 为 `sha256:a9d83141b97e8b067679079540fb5ab305979e1a6676830f2ddf7195492d1708`。在该镜像上完成解析隔离、seccomp/AppArmor、真实 ClamAV 1.5.5/28218 与 EICAR、Worker SIGTERM 排空、V1–V16 逻辑备份、加密定时备份、WAL/PITR 与 pgvector 恢复、Alertmanager 路由，以及 60 秒和 2/4/6 三档稳定性与故障注入演练。
- RC2 镜像供应链证据：247 个组件、246 个已声明、0 个未知许可证；Trivy 0.76.2 新鲜扫描为 0 CRITICAL、0 HIGH、43 MEDIUM、5 LOW（均无上游修复版本）。回环注册表不可变摘要推送与 Cosign v3.1.7 正反向验签通过，但该记录为 `validationOnly: true` 的本地演练，不是官方正式签名。完整证据见[RC2 开源发布候选与部署自验说明](docs/production-readiness/rc2-candidate.md)和[RC2 合规证据](docs/compliance/rc2/README.md)。

### Deployment Self-Verification

- 本项目是开源通用 AI 能力平台，v0.3.0 以源码与 GitHub Release 发布。目标 IdP、授权标注语料与真实账单、目标规格容量与长稳、目标 Prometheus/Alertmanager 值班、异地对象存储/KMS/HSM 与 RPO/RTO、目标内核与恶意样本/特征库刷新、生产部署清单和正式签名策略由部署方在自身环境自验。
- 平台侧本地合成演练不代表任何部署方的生产容量、合规或上线批准；部署方如需正式生产准入，应按 `docs/production-readiness/target-verification.md` 与 `docs/production-readiness/rc2-release-gate.md` 完成自身证据与评审。

### Known Issues

- 候选镜像仍有 43 项 MEDIUM 与 5 项 LOW 漏洞，当前 Ubuntu 仓库无上游修复版本；对高风险或受监管部署，需由部署方安全负责人完成风险接受或采用后续修复版本。
- 本地稳定性数据来自 2 CPU 合成环境，不能作为生产容量承诺；最终发布提交未重新推送官方容器镜像，也未执行正式 KMS/HSM 或 Sigstore keyless 签名。

## [0.2.0] - 2026-12-22

- 多应用 AI 能力中台：能力发布、应用绑定、幂等 Run、预算账本、租约 Worker、流式事件、评测与工作流审批。
- 知识空间、文档修订与 ACL、文件上传、可选 clamd 扫描、每文件独立子 JVM 解析、混合检索、重排和带引用问答。
- JWT 受众与有效期校验、运行期应用停用复核、文档读取权限检查、Worker 停机排空和租约续租。
- Prometheus 指标与告警、监控接入说明、发布回滚手册、备份恢复和隔离演练脚本。
- MIT 许可证、贡献与安全策略、CI、CycloneDX SBOM、许可证清单、第三方声明和镜像级 SBOM。
- 在 v0.2 已合入基线 `7a07d78` 上仅调整版本元数据为 `0.2.0` 并更新发布文档；应用代码对应已验证的 `0f3f319`。JDK 25 与隔离 PostgreSQL 18.6 上 78 项测试通过，190 个 Maven 组件合规清单可复现。发布提交 `17426538dd45df85d76a5d3b911d1691995c12ad`，见 [v0.2.0 Release](https://github.com/HH112-ux/AI-Capability-Platform/releases/tag/v0.2.0)。
