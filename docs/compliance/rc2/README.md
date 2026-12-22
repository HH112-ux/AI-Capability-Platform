# RC2 统一集成候选镜像合规证据（v0.3.0）

本目录保存 `codex/v0.3-rc2-integration` 在提交 `e69e052df24dd71ab69b1772ff5bf20c92c6031a` 上构建的 RC2 本地候选镜像 `ai-capability-platform:0.3.0-rc2-e69e052` 的镜像级 SBOM、许可证清单与新鲜漏洞扫描报告。该应用代码已作为 2026-12-22 发布的 `v0.3.0` 开源源码基线；正式发布提交仅更新发布文档与验证脚本，不改变应用制品。RC1 证据保留在 [`docs/compliance/images`](../images/README.md)，未被覆盖。

## 产物与绑定

| 文件 | 内容 | SHA-256 |
|---|---|---|
| [sbom.cdx.json](sbom.cdx.json) | CycloneDX 1.7，247 个组件，246 个已声明，0 个未知，1 个不适用；时间戳 `2026-12-22T03:55:55Z` | `fd6e293c70cf30bcb8a4b46eb9f228f03fa879c6e777ac9f2c0839d59c2377ac` |
| [image-licenses.json](image-licenses.json) | 机器可读组件与许可证清单，含 Maven 交叉核对与人工归一化记录 | `a5e4d88b260e1229fefefe011930c08d09b46fa38403eb3316a568903fad6e20` |
| [vulnerabilities.json](vulnerabilities.json) | Trivy `0.76.2` 新鲜漏洞扫描归一化报告与门禁结果 | `3901069eeda49c88802183ba654b541b6645353d2896803b14c9e0029d53c3bc` |

- 镜像引用 `ai-capability-platform:0.3.0-rc2-e69e052`，本地镜像 ID 与单平台 manifest digest `sha256:a9d83141b97e8b067679079540fb5ab305979e1a6676830f2ddf7195492d1708`，架构 `arm64`，镜像 OCI revision 标签 `e69e052df24dd71ab69b1772ff5bf20c92c6031a`。
- 镜像内应用 JAR SHA-256 `ee6bc2bcbda5d8764ad737216493ccc40840f338cc66d3e3f5cacca001399b09`，与宿主全量验收 JAR `37a747855c415d7dec91fc4182a3e4b8e6131b0fba640022ee09736586511c09` 的 521 个归档条目在内容、CRC 与大小上一致；压缩字节差异来自构建 JDK 版本。
- 镜像 SBOM 与许可证清单由 `./scripts/generate-image-sbom.sh ai-capability-platform:0.3.0-rc2-e69e052` 生成，重复生成逐字节一致。136 个运行时 BOOT-INF/lib 条目中 135 个与 Maven SBOM 的 SHA-1/SHA-256 吻合，另有 1 个 Spring Boot repackage 工具 JAR；根应用 JAR 哈希与上表一致。
- 漏洞扫描由 `./scripts/generate-image-vulnerability-report.sh --output ...` 对同一镜像执行，扫描时间 `2026-12-22T04:00:02Z`（报告原始字段 `2026-12-22T12:00:02.496105+08:00`），漏洞库内容更新时间 `2026-12-22T01:12:17Z`，Java 索引更新时间 `2026-12-21T01:02:40Z`。结果 48 项（25 个唯一 CVE）：0 CRITICAL、0 HIGH、43 MEDIUM、5 LOW、0 UNKNOWN，均可修复数 0、未修复 48，全部为 Ubuntu 24.04 基础包 `affected` 项，Java 目标 0 项，门禁 `PASS`。

## 边界

- 以上均为本地 RC2 工程候选证据，绑定本地镜像 ID，不是生产注册表不可变摘要，也不替代 P1 至 P8 目标环境实测。`v0.3.0` 以源码与 GitHub Release 发布，本目录产物作为该版本的候选镜像证明随源码和 Release 提供。
- 残留 43 MEDIUM 与 5 LOW 漏洞尚无具名安全负责人书面风险接受，不能表述为镜像无已知漏洞。
- 本次开源发布未推送官方容器镜像，也未执行正式 KMS/HSM 或 Sigstore keyless 签名；部署方如用于生产，应按自身注册表与签名策略重新绑定并完成验签。
- 两个生成脚本的默认输出路径仍为 `docs/compliance/images`；更新 RC2 证据时须先备份或恢复 RC1 产物，避免混淆 RC1 与 RC2 绑定的镜像。
