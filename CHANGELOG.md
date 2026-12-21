# Changelog

项目当前开发候选版本为 `0.3.0`，尚未发布正式版本。v0.3 生产准入在独立分支并行推进，以下记录按可核实的开发阶段汇总，不预设发布日期；具体验证证据与未验证范围见[工程进度](docs/progress.md)和[发布工程准入证据](docs/production-readiness/release-engineering.md)。

## [Unreleased]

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

### Security

- 租户与应用隔离、JWT 受众与有效期校验、运行期应用停用复核和文档读取权限检查。
- 上传文件大小、解析文本、压缩展开、协议长度与并发限制，以及解析子进程超时回收。
- JWT 模式下指标抓取使用独立 `platform.metrics.read` 作用域。
- `PLATFORM_ENVIRONMENT=production` 拒绝开发身份、离线桩、缺失凭据、弱端点和未隔离文件路径，错误不回显秘密。
- 解析容器启用默认拒绝 seccomp，并可叠加 Linux AppArmor；clamd 容器以非 root、无网络、只读根文件系统、丢弃全部能力和受限资源运行，构建时必须显式提供经批准的基础镜像。
- 备份与 WAL 归档默认拒绝缺少异地上传器的生产配置，不把数据库口令或密钥写入命令参数、日志或仓库。
- 运行基础镜像切换为 Ubuntu 24.04 的 `eclipse-temurin:25-jre-noble`，移除 Pebble 与 11 个内嵌 Go 模块，关闭 v0.2 遗留的 12 个未知许可证项。
- 运行阶段安装可用 Ubuntu 安全更新，消除预候选镜像中的 2 项 HIGH 与 9 项可修复 MEDIUM 漏洞。最终镜像仍有 43 项 MEDIUM、5 项 LOW 无上游修复版本，需安全负责人风险接受。

### Verification

- 开发分支按风险执行专项回归。v0.2 发布候选在 `0f3f319` 完成 78 项测试全量验证，交付提交 `a4b9db0` 已合入 `main`。v0.3 身份、模型、运维、数据安全和发布工程分支分别完成专项与全量验证。发布工程分支在 `edc62c72aa0045d81086d02cce817e4d21a36a4c` 上通过 78 项 `clean verify`，验证相同 JDK 下构建字节可复现；镜像 SBOM 为 247 个组件、0 个未知许可证，新鲜漏洞扫描门禁通过，并对本地注册表摘要完成一次性密钥签名与正反向验签。目标环境验证与正式发布授权仍以 `docs/progress.md`、`docs/release-readiness.md` 和[发布工程准入证据](docs/production-readiness/release-engineering.md)为准。
