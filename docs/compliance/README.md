# 开源合规与依赖证明

本目录保存 AI Capability Platform 的 Maven 依赖许可证清单和 CycloneDX SBOM，用于代码审阅、依赖升级、发布核对和安全审计。工程材料不替代针对具体分发方式的法律意见。

## 产物

| 文件 | 用途 |
|---|---|
| [LICENSE](../../LICENSE) | 项目自身许可证，MIT，版权署名为 Caspian |
| [sbom.cdx.json](sbom.cdx.json) | CycloneDX 1.6 JSON SBOM，包含组件版本、包 URL、SHA-256 等摘要、许可证、外部链接和依赖图 |
| [dependency-licenses.json](dependency-licenses.json) | 机器可读许可证清单，补充 Maven `compile`、`runtime`、`test` 作用域、直接/传递关系、标识校正依据、人工复核项和嵌入组件记录 |
| [THIRD_PARTY_NOTICES.md](../../THIRD_PARTY_NOTICES.md) | 面向开发者和分发审阅的第三方组件声明，由同一份清单生成 |
| [generate-compliance.sh](../../scripts/generate-compliance.sh) | 使用固定版本插件重新生成并校验全部产物 |
| [check_compliance.py](../../scripts/compliance/check_compliance.py) | 检查覆盖、许可证、依赖图、可复现性约束、凭据与本机路径泄漏 |
| [镜像合规说明](images/README.md) | 运行镜像级 SBOM、包许可证清单、归一化依据和待复核项 |
| [镜像 SBOM](images/sbom.cdx.json) | 发布候选运行镜像的 CycloneDX 1.7 文档 |
| [镜像许可证清单](images/image-licenses.json) | 运行镜像组件的机器可读许可证清单与 Maven 交叉核对 |
| [镜像漏洞报告](images/vulnerabilities.json) | Trivy `0.76.2` 新鲜漏洞扫描、数据库元数据、严重级别汇总与门禁结果 |
| [generate-image-sbom.sh](../../scripts/generate-image-sbom.sh) | 从本地精确候选镜像生成并校验镜像级 SBOM 与许可证清单 |
| [generate-image-vulnerability-report.sh](../../scripts/generate-image-vulnerability-report.sh) | 刷新漏洞库、扫描本地精确镜像并在 `CRITICAL`/`HIGH` 时失败 |
| [发布工程准入证据](../production-readiness/release-engineering.md) | 版本固化、漏洞修复、摘要推送、签名验证与最终候选验收边界 |

## 当前快照

- 项目自身在 `pom.xml` 中声明 `MIT`，根 SBOM 组件指向正确的 GitHub 仓库、问题和源码地址。
- 当前解析出 190 个第三方 Maven 组件，其中 18 个直接依赖、172 个传递依赖；Maven 作用域为 `compile` 139 个、`runtime` 9 个、`test` 42 个。
- 190 个组件均有许可证元数据，没有未填写的许可证字段。许可证来自解析后的实际 POM，不由人工凭记忆补录。
- CycloneDX 对三处旧 POM 元数据的标识不准确：`org.antlr:antlr-runtime:3.5.3`、`org.antlr:ST4:4.3.4` 和 `com.tngtech.archunit:archunit:1.5.1` 的 BSD 部分。生成器根据上游许可证页面及固定版本源码包文件头校正为 `BSD-3-Clause`，原始值、校正值和依据保存在 `dependency-licenses.json`。
- 12 个组件进入人工复核清单，涉及多许可证声明或非宽松许可证。`pom.xml` 和清单不替上游选择许可证；Logback、Jakarta Annotation、ArchUnit、HdrHistogram、JUnit 和 JNA 的声明均按原样保留。
- `scope: required` 是 CycloneDX 的依赖必要性语义，不是 Maven 作用域。Maven 作用域写入每个组件的 `platform.maven.scopes` 属性，避免把 `test` 依赖误判为运行期依赖。

### 嵌入组件人工复核

Maven 插件只解析坐标依赖。对带内嵌许可元数据的 jar 做了人工核对，机器可读结果位于 `dependency-licenses.json` 的 `embeddedAudit`：

- `org.postgresql:postgresql:42.7.15`：内嵌 `com.ongres.scram:scram-client:3.2`、`scram-common:3.2`、`com.ongres.stringprep:saslprep:2.2`、`stringprep:2.2`，jar 内许可文本均为 BSD-2-Clause。
- `com.github.docker-java:docker-java-transport-zerodep:3.7.1`：重打包 `httpclient5:5.5.1`、`httpcore5:5.3.6` 和 `httpcore5-h2:5.3.6`，内嵌 Maven 坐标、重定位类包及 NOTICE 指向 Apache-2.0。
- `org.testcontainers:testcontainers:2.0.5`：内嵌 FastDoubleParser 的许可证文件互相冲突，且存在未见可读纯文本许可证的 BouncyCastle 重打包类。该项标记为 `needs-review`。宿主组件仅处于 `test` 作用域，当前不会进入应用运行制品；在把相关代码带入任何分发物之前必须完成上游复核。

这些人工核对与具体宿主版本绑定。`check_compliance.py` 会在宿主版本消失时失败，提醒维护者重新检查新 jar；它不替代完整的二进制成分分析。

## 镜像级证明

版本 `0.3.0` 的发布工程候选镜像 `ai-capability-platform:0.3.0-candidate-edc62c7` 已生成 [CycloneDX 1.7 镜像 SBOM](images/sbom.cdx.json)、[镜像许可证清单](images/image-licenses.json) 和 [新鲜漏洞报告](images/vulnerabilities.json)。镜像绑定发布工程代码提交 `edc62c72aa0045d81086d02cce817e4d21a36a4c`，本地镜像 ID 与 OCI manifest digest 为 `sha256:2fb79904a3e2b19ca87eaab5968d05c677fab4dd06d8af1b2a1c061de52f2202`。

镜像快照包含 247 个组件，包括 108 个 Ubuntu 24.04 dpkg 软件包、Eclipse Temurin JRE `25.0.5.1+2-LTS`、137 个 Maven 运行制品和 1 个发行版标识。246 个组件有许可证元数据，0 个组件缺少可核验许可证，1 个发行版标识不适用。v0.2 候选镜像中的 12 个未知项来自 Ubuntu 26.04 基础镜像携带的 Pebble 二进制与 11 个 Go 模块，本分支通过改用 Ubuntu 24.04 的 `eclipse-temurin:25-jre-noble` 基础镜像真实移除这些组件，生成器断言 0 未知项并保留 0 个复核项。

镜像证明与 Maven SBOM 和 `dependency-licenses.json` 交叉核对。135 个内嵌 Maven JAR 的 SHA-1 与 SHA-256 和 Maven 清单完全一致，Trivy 对 2 个嵌入 POM 元数据的误识别和 1 个 Okio 版本误标已记录依据并校正。3 项保留的许可证表述差异和人工覆盖依据详见[镜像合规说明](images/README.md)。

新鲜漏洞扫描使用 Trivy `0.76.2` 和 `2026-12-21T01:14:49Z` 更新的漏洞库。加固前预候选镜像检出 59 项（2 HIGH、52 MEDIUM、5 LOW，其中 11 项可修复）；安装 4 个 Ubuntu 安全更新后，最终镜像为 0 CRITICAL、0 HIGH、43 MEDIUM、5 LOW，Java JAR 命中 0 项，门禁判定为 `PASS`。剩余 48 项在当前 Ubuntu 24.04 仓库无修复版本，仍需安全负责人书面风险接受。

镜像产物通过 `./scripts/generate-image-sbom.sh --check ai-capability-platform:0.3.0-candidate-edc62c7` 验证可逐字节复现。漏洞门禁可通过 `./scripts/generate-image-vulnerability-report.sh ai-capability-platform:0.3.0-candidate-edc62c7` 复核。该证明绑定本地 `arm64` 镜像 ID，正式发布仍需对获得授权的生产注册表不可变摘要重新生成证明并完成正式签名。

## 生成与校验

本地需要 JDK 25、仓库自带 Maven Wrapper 和 Python 3。首次执行会从 Maven 仓库下载固定版本的 `cyclonedx-maven-plugin:2.9.3` 与 `maven-dependency-plugin:3.11.0`，不需要任何项目或模型凭据。

```bash
./scripts/generate-compliance.sh
./scripts/generate-compliance.sh --check
```

生成器执行以下步骤：

1. 以 `compile`、`runtime`、`test` 作用域生成原始 CycloneDX 1.6 JSON，关闭随机序列号。
2. 以固定版本的 Maven Dependency Plugin 输出结构化依赖树，核对每个 Maven 坐标、直接/传递关系和实际作用域。
3. 应用已审阅的许可证规范化规则，写入 Maven 属性，排序组件和依赖边，并将时间戳固定为 `SOURCE_DATE_EPOCH` 或最近一次修改 `pom.xml` 的提交时间。
4. 生成机器可读清单与 `THIRD_PARTY_NOTICES.md`，随后运行结构、覆盖、许可证、链接、敏感信息和本机路径检查。

`--check` 会重新生成到临时目录，使用已提交 SBOM 的时间戳，并与三个提交产物逐字节比较。相同依赖解析结果和固定插件版本应生成完全相同的文件；差异意味着依赖、插件输出或人工规则变化，需要审阅后提交。CI 在完整构建后运行该检查。

如需指定可复现时间：

```bash
SOURCE_DATE_EPOCH=1797827544 ./scripts/generate-compliance.sh
```

## 范围与维护

- 覆盖范围是 `pom.xml` 在该快照解析出的 Maven 第三方制品。根项目自身不计入 190 个组件，项目许可证见 [LICENSE](../../LICENSE)。
- Maven 清单不包含 Maven 构建插件、Docker 基础镜像与操作系统包、PostgreSQL 扩展（例如 pgvector）、外部模型、Ollama、IdP 或其他外部服务，也不声称完成全部重打包类的逐类审计。最终运行镜像的包与许可证另见上述镜像级证明，每次更新基础镜像或发布版本后需重新生成和审阅。
- 依赖升级后运行生成器并审阅差异。若 `dependency-licenses.json` 的复核项、许可证、规范化依据或嵌入审计发生改变，应与代码改动一起审阅；不得为了通过检查静默删除冲突项。
- 分发制品时保留上游 `LICENSE`、`NOTICE` 和其他随包许可文本。若修改第三方代码或改变链接、打包方式，应重新评估对应许可证义务。
- 清单只记录公开依赖元数据和公开证据，不包含密钥、令牌、本机路径或私人配置。
