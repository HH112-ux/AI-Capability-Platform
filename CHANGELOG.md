# Changelog

本项目当前版本为 `0.1.0-SNAPSHOT`，尚未发布正式版本。以下记录按可核实的开发阶段汇总，不预设发布日期；具体验证证据与未验证范围见[工程进度](docs/progress.md)。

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

### Security

- 租户与应用隔离、JWT 受众与有效期校验、运行期应用停用复核和文档读取权限检查。
- 上传文件大小、解析文本、压缩展开、协议长度与并发限制，以及解析子进程超时回收。
- JWT 模式下指标抓取使用独立 `platform.metrics.read` 作用域。
- `PLATFORM_ENVIRONMENT=production` 拒绝开发身份、离线桩、缺失凭据、弱端点和未隔离文件路径，错误不回显秘密。
- 解析容器启用默认拒绝 seccomp，并可叠加 Linux AppArmor；clamd 容器以非 root、无网络、只读根文件系统、丢弃全部能力和受限资源运行，构建时必须显式提供经批准的基础镜像。
- 备份与 WAL 归档默认拒绝缺少异地上传器的生产配置，不把数据库口令或密钥写入命令参数、日志或仓库。

### Verification

- 开发分支按风险执行专项回归。发布候选已在 `0f3f319` 完成 78 项测试全量验证，并补充隔离解析、真实 `SIGTERM`、备份恢复、告警规则和镜像 SBOM 证据，交付提交 `a4b9db0` 已合入 `main`。`codex/v0.3-operations` 完成 97 项全量验证与 V14 隔离备份恢复演练，新增生产配置守卫、V14 聚合与心跳指标专项。目标 IdP、真实模型费用与质量、容量和生产监控接入状态以 `docs/progress.md` 与 `docs/release-readiness.md` 为准。
