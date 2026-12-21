# 运行镜像级 SBOM 与许可证清单

本目录保存发布候选运行镜像的 CycloneDX 1.7 SBOM 和包的许可证清单，用于核对容器运行时与开源分发义务。内容由固定工具从实际镜像内容生成，不构成法律意见。

## 产物

| 文件 | 用途 |
|---|---|
| [sbom.cdx.json](sbom.cdx.json) | 镜像根组件、247 个组件、依赖图、摘要、许可证与人工归一化记录 |
| [image-licenses.json](image-licenses.json) | 机器可读组件与许可证清单，包含组件类别、镜像路径、状态、补充依据、Maven 交叉核对和待复核项 |
| [vulnerabilities.json](vulnerabilities.json) | Trivy `0.76.2` 新鲜漏洞扫描的归一化报告、数据库时间、严重级别汇总与门禁结果 |
| [generate-image-sbom.sh](../../../scripts/generate-image-sbom.sh) | 从本地精确镜像重新生成并校验上述两个文件 |
| [generate-image-vulnerability-report.sh](../../../scripts/generate-image-vulnerability-report.sh) | 刷新漏洞库、扫描本地镜像、写入门禁报告并在 `CRITICAL`/`HIGH` 时失败 |

## 当前快照

- 发布工程代码提交为 `edc62c72aa0045d81086d02cce817e4d21a36a4c`，应用版本 `0.3.0`，镜像标签为 `ai-capability-platform:0.3.0-candidate-edc62c7`。
- 本地镜像 ID 与 OCI manifest digest 为 `sha256:2fb79904a3e2b19ca87eaab5968d05c677fab4dd06d8af1b2a1c061de52f2202`，操作系统为 Linux，架构为 `arm64`。
- 基础运行镜像固定为 `eclipse-temurin:25-jre-noble@sha256:e1f573688f5faf6da5726c0edc3a52bfd8b160f512532ba3aa5a37a79d5c9ffb`，解析为 Ubuntu 24.04，镜像内 Java 运行时为 Eclipse Adoptium Temurin JRE `25.0.5.1+2-LTS`。
- 应用运行 JAR 的 SHA-256 记录在 `image-licenses.json` 的 `image.applicationJarSha256` 字段。
- SBOM 生成工具固定为 Trivy `0.76.2`，仅运行 `license` 扫描并启用 `--license-full`；漏洞扫描由独立脚本与 [vulnerabilities.json](vulnerabilities.json) 记录。
- 快照时间戳固定为 `2026-12-21T06:26:23Z`，来自最近一次修改镜像输入的提交时间。

## 组件与许可证结果

| 分类 | 数量 | 说明 |
|---|---:|---|
| Ubuntu 发行版标识 | 1 | `ubuntu 24.04`，许可证标记为不适用 |
| Ubuntu dpkg 软件包 | 108 | 从 `/var/lib/dpkg` 与镜像内版权信息识别 |
| Java 运行时 | 1 | Eclipse Temurin JRE `25.0.5.1+2-LTS`，依据镜像内 `NOTICE` 与 `release` 标识 |
| Maven 运行制品 | 137 | 根应用 JAR、135 个与 Maven SBOM 哈希一致的内嵌依赖、1 个 Spring Boot repackage 工具 JAR |
| 合计 | 247 | 246 个有许可证元数据，0 个未知，1 个不适用 |

v0.2 候选使用的 Ubuntu 26.04 基础镜像曾带入 Pebble 二进制与 11 个 Go 模块，形成 12 个未知许可证项。本分支切换至 Ubuntu 24.04 的 `eclipse-temurin:25-jre-noble` 后，这些组件不再存在于运行镜像，`reviewItems` 为空。生成器通过精确组件数与许可证状态断言防止未知项被静默忽略。平台自身版权和许可证见根目录 [LICENSE](../../../LICENSE) 与 [README](../../../README.md)。

## 归一化与交叉核对

Trivy 原始输出保留在生成过程中，提交产物记录了以下人工复核变化。脚本对这些变化设置了精确断言，基础镜像、依赖或版本变化时会失败并要求重新审阅。

- 排除 `nimbus-jose-jwt-10.9.1.jar` 内 2 个被 Trivy 识别为独立 Maven 坐标的 POM 元数据项。它们与宿主 JAR 共享相同 SHA-1，且归档内不存在对应包名的 class 文件，属于嵌入式元数据而非独立制品。
- 将 `com.squareup.okio:okio:3.5.0` 校正为 `3.6.0`。归档文件名、SHA-1 与已审计 Maven SBOM 均对应 3.6.0，原始 Trivy 坐标写入 `normalizations`。
- 对 26 个 Trivy 缺少许可证字段的 Maven 运行制品，依据 SHA-1 与 SHA-256 完全一致的已审计 Maven 清单补充许可证。
- 对 3 个同源码 Debian 二进制包补充许可证。`libncursesw6`、`openssl` 与 `p11-kit-modules` 与同源码包的其他二进制共享许可证集合，依据写入 `licenseEnrichments`。
- 对 3 个 Debian 包使用镜像内版权文件人工校正。`libgcc-s1`（`14.2.0-4ubuntu2~24.04.2`）与 `libstdc++6`（同版本）采用 `GPL-3.0-or-later WITH GCC-exception-3.1`。`libcrypt1`（`1:4.4.36-4build1`）采用 `LGPL-2.1-or-later`，详细证据记录在清单中。
- 补充 Eclipse Temurin JRE 的许可证表达式 `GPL-2.0 WITH Classpath-exception-2.0`，依据 `/opt/java/openjdk/NOTICE` 与 `/opt/java/openjdk/release`。
- 保留 Trivy 与 Maven 清单之间的 3 项许可证表述差异，没有静默覆盖。Apache POI 与 `poi-scratchpad` 的 JAR 中由 Trivy 额外识别到 MIT，`jakarta.annotation-api` 的 classpath exception 表达式写法存在差异。清单同时记录两侧结果供发布审阅。

## 复现与校验

需要本地存在精确候选镜像，并安装 Docker、Trivy `0.76.2` 和 Python 3。Trivy 以离线方式读取已填充的本地许可证与 Java 索引，不访问模型、IdP 或项目秘密。

```bash
./scripts/generate-image-sbom.sh ai-capability-platform:0.3.0-candidate-edc62c7
./scripts/generate-image-sbom.sh --check ai-capability-platform:0.3.0-candidate-edc62c7
```

`--check` 在临时目录重新扫描并比较两个产物，只有逐字节一致才成功。时间戳可由 `SOURCE_DATE_EPOCH` 指定，默认取最近一次修改 `Dockerfile`、`pom.xml`、`src/main` 等镜像输入的提交时间。

更新基础镜像或依赖后，生成器可能因组件数、版本、许可证集合或人工规则变化而失败。处理步骤是先审阅新镜像原始扫描结果，确认差异来源，再更新规则、断言和文档，不能为通过检查删除未知项或放宽人工复核。

## 范围与限制

- 覆盖最终运行镜像内的操作系统包、JRE、应用 JAR 与内嵌 Maven 依赖，不包含构建阶段镜像、外部 PostgreSQL、pgvector、ClamAV、模型或 IdP。
- 当前镜像只在本地回环注册表完成了摘要与签名流程验证，未发布至生产注册表。根 PURL 绑定本地镜像 ID 和内容摘要。正式发布后需对生产不可变摘要重新生成产物。
- SBOM 生成只执行许可证与成分发现；漏洞结果见独立的新鲜扫描报告 [vulnerabilities.json](vulnerabilities.json) 和[发布工程准入证据](../../production-readiness/release-engineering.md)。最终镜像仍有 43 项 MEDIUM 与 5 项 LOW 无上游修复版本，不能声明镜像无已知漏洞。
- Debian 版权文件可能逐文件声明多个许可证，Trivy 输出的部分标识并非严格 SPDX。清单保留原始标识与人工校正依据，分发前仍需结合具体打包和链接方式确认通知与源码提供义务。
