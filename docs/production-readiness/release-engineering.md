# 发布工程与供应链准入证据

本文记录 v0.3 发布工程工作流（`codex/v0.3-release-engineering`，基线 `main` 提交 `7a07d78`）的版本固化、镜像加固、开源合规、新鲜漏洞扫描、本地注册表摘要验证、签名与最终候选全量验收证据。当前仍属于生产准入的工程证据阶段，未向生产注册表发布镜像，也未获得正式生产发布授权，生产发布结论保持 **NO-GO**。

本分支的历史镜像与测试结果绑定发布工程分支提交 `edc62c7`，不包含 P1 至 P7 其他独立分支的改动。五条工作流合入后的统一复验结果记录在下一节，取代这些历史数据用于当前 RC1 判断。

## 统一 RC1 候选供应链证据

五条功能分支合入 `codex/v0.3-candidate` 后，统一候选已在 `6ad0dda2cbac7818660fb604e23c6e4ca0552e02` 与镜像 `ai-capability-platform:0.3.0-rc1-6ad0dda` 上重新完成全部供应链验证。以下结果替代本页后续 `edc62c7` 分支历史数据作为当前 RC1 证据，完整 P1 至 P8 矩阵见[RC1 统一候选报告](rc1-candidate.md)。

| 项目 | 统一 RC1 结果 | 证据 |
|---|---|---|
| 被测提交与镜像 | `6ad0dda2cbac7818660fb604e23c6e4ca0552e02`，`sha256:034d26ddf87d5a789acea3f48d356b57388c4a412b1da1441449cb4c29dae809` | [verification-summary.json](evidence/rc1/verification-summary.json) |
| 全量自动化验收 | `./mvnw -B -ntp clean verify` 145 项通过，0 失败、0 错误、0 跳过。Python 契约测试 20 项通过 | [verification-summary.json](evidence/rc1/verification-summary.json) |
| Maven 合规 | 190 个组件，直接 18，传递 172，12 个复核项，3 组嵌入审计，`--check` 通过 | [Maven SBOM](../compliance/sbom.cdx.json)、[依赖许可证清单](../compliance/dependency-licenses.json)、[第三方声明](../../THIRD_PARTY_NOTICES.md) |
| 镜像 SBOM 与许可证 | 247 个组件，246 个已声明，0 个未知，1 个不适用，135 个嵌入 Maven JAR 哈希一致，`--check` 逐字节复现 | [镜像 SBOM](../compliance/images/sbom.cdx.json)、[镜像许可证清单](../compliance/images/image-licenses.json) |
| 新鲜漏洞扫描 | Trivy `0.76.2`，漏洞库更新于 `2026-12-22T01:12:17Z`，报告生成于 `2026-12-22T02:44:43Z`。0 CRITICAL、0 HIGH、43 MEDIUM、5 LOW，可修复 0，门禁 PASS | [vulnerabilities.json](../compliance/images/vulnerabilities.json) |
| 摘要与签名演练 | 回环注册表 manifest digest 与本地镜像 ID 一致，Cosign `v3.1.7` 正向退出 0，错误公钥退出 1，签名 subject 与 bundle 摘要核对通过。使用一次性本地密钥且离线验证阈值设零 | [signature.json](evidence/rc1/signature/signature.json)、[rc1-signature.md](rc1-signature.md) |
| 应用 JAR | 宿主全量验收 JAR SHA-256 `c25358bd6b63a8853eb128418ea347fc858ee4b1f94c195174c6bfc964b114d5`，镜像内 JAR SHA-256 `0d79dff810d898b813b3afd5a63933347c8f7c08bd5ead5c4eb8eba2835e07e5`。513 个归档条目内容、顺序、大小、CRC、时间戳与权限一致，字节差异仅来自构建 JDK 的 ZIP 扩展字段输出 | [verification-summary.json](evidence/rc1/verification-summary.json) |

统一 RC1 候选仍未取得正式生产发布资格。生产注册表不可变保留、KMS/HSM 正式签名密钥、透明日志或经批准策略、安全负责人书面残留风险接受、目标环境 P1 至 P7 验收以及用户明确发布授权均未完成。以下“版本与构建输入”至“最终代码提交全量验收”保留发布工程分支的历史构建过程，用于追溯版本和镜像加固来源，不代表当前统一候选只包含该分支改动。

## 发布工程分支历史记录（edc62c7）

以下各节保留 `codex/v0.3-release-engineering` 独立开发阶段的版本、镜像、扫描与签名过程，用于追溯 RC1 基线来源，不表示当前统一候选仍只包含该分支或仍停留在该镜像。

### 历史结论摘要

| 项目 | 当前结果 | 证据与边界 |
|---|---|---|
| 正式候选版本号 | POM 版本已确定为 `0.3.0` | 版本仍为待授权候选，尚未创建 Git 标签或正式发布 |
| 12 个未知许可证项 | 已真实关闭，当前镜像 0 个未知项 | 切换至 Ubuntu 24.04 的 `eclipse-temurin:25-jre-noble`，移除 Pebble 与 11 个 Go 模块；未使用许可证忽略或静默覆盖 |
| 镜像 SBOM 与许可证 | 247 个组件，246 个已声明，0 个未知，1 个不适用 | [镜像许可证清单](../compliance/images/image-licenses.json) 与 [镜像 SBOM](../compliance/images/sbom.cdx.json) 可逐字节复现 |
| 新鲜漏洞扫描 | `0 CRITICAL / 0 HIGH / 43 MEDIUM / 5 LOW`，门禁 `PASS` | 全部 48 项为 Ubuntu 24.04 仓库当前无修复版本的 `affected` 项，安全风险接受仍待负责人确认 |
| 本地摘要发布与签名 | 已对最终镜像摘要完成本地注册表推送、签名与验签 | 使用一次性本地密钥和回环注册表；生产注册表、正式 KMS/HSM 签名与透明日志发布尚未执行 |
| 最终代码提交全量验证 | 78 项测试通过，0 失败、0 错误、0 跳过 | 被测提交为 `edc62c72aa0045d81086d02cce817e4d21a36a4c`，同工具链构建已可字节复现 |
| 正式生产发布授权 | 未获得 | 目标环境 IdP、真实模型账单与质量、容量、告警路由、灾备与文件隔离验收和最终合并候选全量验收均未完成 |

## 版本与构建输入

### 提交与版本

| 项目 | 值 |
|---|---|
| 工作分支 | `codex/v0.3-release-engineering` |
| 基线 | `main` 的 `7a07d78d9867adc56189fed0e76a6a8e49823225` |
| 发布工程代码提交 | `edc62c72aa0045d81086d02cce817e4d21a36a4c` |
| 应用版本 | `0.3.0` |
| 数据库版本（本分支） | PostgreSQL 18.6，Flyway V1 至 V13 |
| 构建平台 | Linux `arm64`，本机构建，尚未推送生产注册表 |

发布工程代码包含两个提交：

1. `bfb6be36dd501cdb7cba076d3bc66cb2b9d8e995`：`build(release): harden 0.3.0 candidate image inputs`，确定 `0.3.0` 版本，切换 Ubuntu 24.04 运行基础镜像，固定基础镜像摘要，增加 OCI 版本标签、运行阶段安全更新和漏洞门禁脚本。
2. `edc62c72aa0045d81086d02cce817e4d21a36a4c`：`build(release): make application archives reproducible`，在 POM 中固定 `project.build.outputTimestamp`，消除同一提交重复构建时 JAR 归档时间戳变化。

### 固定构建输入

`Dockerfile` 通过构建参数固定本地验证使用的多阶段基础镜像摘要：

| 阶段 | 镜像引用与摘要 |
|---|---|
| Maven 构建阶段 | `maven:3.9-eclipse-temurin-25@sha256:93b8a14ea2f412782e4e842651273b4d903e35cc496284f178fbbe2d67d00976` |
| 运行阶段 | `eclipse-temurin:25-jre-noble@sha256:e1f573688f5faf6da5726c0edc3a52bfd8b160f512532ba3aa5a37a79d5c9ffb` |

运行镜像内容为 Ubuntu 24.04、Eclipse Temurin JRE `25.0.5.1+2-LTS`。构建阶段使用 Temurin JDK `25.0.4.1+1`，本地全量测试使用宿主机 JDK `25.0.2`。

运行阶段执行 `apt-get update && apt-get upgrade -y --no-install-recommends`，并清理 apt 列表，构建时实际升级 4 个系统包：

| 软件包 | 升级前 | 升级后 |
|---|---|---|
| `dpkg` | `1.22.6ubuntu6.6` | `1.22.6ubuntu6.7` |
| `login` | `1:4.13+dfsg1-4ubuntu3.2` | `1:4.13+dfsg1-4ubuntu3.4` |
| `passwd` | `1:4.13+dfsg1-4ubuntu3.2` | `1:4.13+dfsg1-4ubuntu3.4` |
| `perl-base` | `5.38.2-3.2ubuntu0.7` | `5.38.2-3.2ubuntu0.9` |

镜像还写入 OCI 标签，包括版本 `0.3.0`、代码提交 `edc62c72aa0045d81086d02cce817e4d21a36a4c`、项目源码地址和 `MIT` 许可证。认证和外部凭据不参与构建。

本地构建命令：

```bash
docker build --pull=false \
  --build-arg VERSION=0.3.0 \
  --build-arg VCS_REF="$(git rev-parse HEAD)" \
  -t ai-capability-platform:0.3.0-candidate-edc62c7 .
```

### 发布工程分支本地候选镜像（edc62c7）

| 项目 | 值 |
|---|---|
| 本地标签 | `ai-capability-platform:0.3.0-candidate-edc62c7` |
| 本地镜像 ID 与 OCI manifest digest | `sha256:2fb79904a3e2b19ca87eaab5968d05c677fab4dd06d8af1b2a1c061de52f2202` |
| 镜像创建时间 | `2026-12-21T06:31:47Z` |
| 架构与操作系统 | Linux `arm64`，Ubuntu 24.04 |
| 镜像内应用 JAR SHA-256 | 记录于[镜像许可证清单](../compliance/images/image-licenses.json)的 `image.applicationJarSha256` 字段 |
| 应用 JAR 压缩包内嵌入制品 | 477 个条目，与本地全量验证 JAR 的解压内容逐项一致 |

## 许可证与 SBOM

### Maven 依赖证明

在 `0.3.0` 版本上重新生成并校验 Maven 合规产物。`./scripts/generate-compliance.sh --check` 通过，190 个 Maven 组件均保持可复现：

| 项目 | 结果 |
|---|---|
| 第三方 Maven 组件 | 190 个，直接依赖 18 个、传递依赖 172 个 |
| Maven 作用域 | `compile` 139 个、`runtime` 9 个、`test` 42 个 |
| 人工复核项 | 12 个涉及多许可证或条件性许可证的声明，原样保留上游选择 |
| 嵌入组件审计 | 3 组，`testcontainers` 内嵌许可冲突仍标记为 `needs-review`，不进入运行制品 |
| 产物 | [root SBOM](../compliance/sbom.cdx.json)、[依赖许可证清单](../compliance/dependency-licenses.json)、[THIRD_PARTY_NOTICES.md](../../THIRD_PARTY_NOTICES.md) |

### 镜像级证明与 12 个未知项关闭

运行镜像已生成 CycloneDX 1.7 SBOM 与许可证清单。`./scripts/generate-image-sbom.sh --check ai-capability-platform:0.3.0-candidate-edc62c7` 通过，两个产物逐字节复现。

| 分类 | 数量 | 说明 |
|---|---:|---|
| Ubuntu 发行版标识 | 1 | `ubuntu 24.04`，许可证状态为不适用 |
| Eclipse Temurin JRE | 1 | `25.0.5.1+2-LTS`，声明 `GPL-2.0 WITH Classpath-exception-2.0` |
| Ubuntu dpkg 软件包 | 108 | 来自镜像内 dpkg 数据库与版权信息 |
| Maven 运行制品 | 137 | 根应用 JAR、135 个哈希一致的嵌入依赖、1 个 Spring Boot repackage 工具 JAR |
| 合计 | 247 | 246 个已声明许可证，0 个未知，1 个不适用 |

v0.2 候选镜像中的 12 个未知许可证项来自 Ubuntu 26.04 基础镜像携带的 Pebble 二进制和 11 个内嵌 Go 模块。本分支将运行基础镜像切换为 Ubuntu 24.04 的 `eclipse-temurin:25-jre-noble`，构建产物中已不存在这些组件。生成器同步更新 Ubuntu 包版本映射与精确断言，要求仍为 247 个组件、246 个已声明、0 个未知、0 个复核项；若组件数或未知项重新出现，脚本会失败并要求人工审阅。该处理没有删除、忽略或静默覆盖许可证项。

镜像清单保留 3 项 Trivy 与 Maven 许可证表述差异，135 个嵌入 Maven JAR 的 SHA-1 与 SHA-256 和 Maven 清单完全一致。许可证清单用于审计和分发核对，不构成法律意见。

## 新鲜漏洞扫描与修复

### 扫描工具与数据库

| 项目 | 值 |
|---|---|
| 扫描工具 | Trivy `0.76.2` |
| 漏洞库版本 | `trivy-db` version 2 |
| 漏洞库更新时间 | `2026-12-21T01:14:49Z` |
| 漏洞库下载时间 | `2026-12-21T06:02:43Z` |
| Java 索引库更新/下载时间 | `2026-12-21T01:02:40Z` / `2026-12-21T06:04:15Z` |
| 最终镜像扫描时间 | `2026-12-21T06:32:17Z` |
| 门禁脚本 | `scripts/generate-image-vulnerability-report.sh` |
| 最终机器可读报告 | [vulnerabilities.json](../compliance/images/vulnerabilities.json) |

扫描命令默认刷新漏洞库和 Java 索引库，按镜像摘要记录 Trivy 版本、数据库更新时间、镜像元数据、各目标结果与全部漏洞明细。脚本在出现 `CRITICAL` 或 `HIGH` 时以非零状态退出。本网络环境默认的 `mirror.gcr.io` 不可达，本次通过 `ghcr.io/aquasecurity/trivy-db:2` 与 `ghcr.io/aquasecurity/trivy-java-db:1` 完成更新，可用环境变量 `TRIVY_DB_REPOSITORY` 与 `TRIVY_JAVA_DB_REPOSITORY` 覆盖。

### 修复前后结果

| 镜像 | CRITICAL | HIGH | MEDIUM | LOW | 合计 | 可修复 | Java JAR 命中 |
|---|---:|---:|---:|---:|---:|---:|---:|
| 加固前预候选 `ec0ca842...` | 0 | 2 | 52 | 5 | 59 | 11 | 0 |
| 最终候选 `2fb79904...` | 0 | 0 | 43 | 5 | 48 | 0 | 0 |

加固前发现的两项 HIGH 均为 `shadow-utils` 的 `CVE-2026-150246`，影响 `login` 与 `passwd`，Ubuntu 仓库已提供修复版本 `1:4.13+dfsg1-4ubuntu3.4`。运行阶段安装更新后，2 项 HIGH、9 项可修复 MEDIUM 全部消除，Trivy 对最终镜像的 `CRITICAL`/`HIGH` 门禁判定为 `PASS`。

最终镜像仍有 48 条 `affected` 记录，对应 25 个唯一 CVE，分布在 16 个 Ubuntu 基础软件包，主要为 `libgnutls30t64`、`gcc-14-base`、`libgcc-s1`、`libstdc++6`、`libc-bin`、`libc6`、`locales`、`libssl3t64`、`openssl`、`dash` 等。当前 Ubuntu 24.04 仓库没有这些项的修复版本，`fixable` 为 0。该结果不能表述为镜像无已知漏洞，安全负责人必须在生产放行前评估并书面接受或处置这些 MEDIUM/LOW 风险。

## 不可变摘要与镜像签名验证

### 本地 OCI 注册表推送

为验证摘要推送与签名流程，启动仅监听本机回环地址的临时 `registry:3` 注册表，推送最终本地候选镜像并读取 `Docker-Content-Digest`：

| 项目 | 值 |
|---|---|
| 本地临时引用 | `127.0.0.1:5055/ai-capability-platform:0.3.0-candidate` |
| 推送 manifest digest | `sha256:2fb79904a3e2b19ca87eaab5968d05c677fab4dd06d8af1b2a1c061de52f2202` |
| 按摘要引用 | `sha256:2fb79904a3e2b19ca87eaab5968d05c677fab4dd06d8af1b2a1c061de52f2202` |
| manifest 类型 | `application/vnd.oci.image.manifest.v1+json` |
| 与本地镜像 ID 关系 | 推送后回读的 manifest 内容 SHA-256 与本地镜像 ID 一致 |

发布和部署应始终引用带 `@sha256:` 的摘要。临时注册表仅用于本机验证，已在验证后删除其容器、网络与数据卷；未向任何生产或公共注册表推送镜像。

### Cosign 签名与离线验签

使用官方 `cosign v3.1.7`（Git 提交 `b885999ed48e497e2d8992e9bb89a3b69eedf687`，Linux `arm64` 镜像）在本地验证密钥签名与验签。一次性私钥在独立 Docker 卷中生成，密码为随机临时值，仅在单次执行环境中存在；私钥未写入仓库、日志或文档，验证完成后密钥卷已删除。只保留公开验证材料：

| 项目 | 值 |
|---|---|
| 签名摘要引用 | `platform-v03-registry:5000/ai-capability-platform@sha256:2fb79904a3e2b19ca87eaab5968d05c677fab4dd06d8af1b2a1c061de52f2202` |
| 签名 manifest digest | `sha256:471c9afe8d5a9c9601f888ff04f74756fd109d0cb2a28c59d30341fef31f5b6e` |
| 一次性公钥文件 | [cosign-validation.pub](evidence/release-engineering/cosign-validation.pub) |
| 公钥 SHA-256 | `60968587575d63c5dd2adf85a44341a7ffa3725eabffbab77c714dc0c4600910` |
| 签名配置 | 移除 Fulcio、OIDC、Rekor 与 TSA 的离线验证配置 |
| 正向验签 | 退出码 0，验签结果中的 `docker-manifest-digest` 与最终镜像摘要一致 |
| 错误公钥反向测试 | 使用另一把一次性公钥验签退出码 1，错误为 `accepted signatures do not match threshold, Found: 0, Expected 1` |

正向验签使用 `--rekor-threshold=0 --timestamp-threshold=0` 跳过透明日志和时间戳要求，cosign 同时输出不安全告警。该设置只适用于本地离线密码学验证，不能作为生产验签策略。完整公开记录见 [cosign-validation-verify.json](evidence/release-engineering/cosign-validation-verify.json)。

正式发布前仍需完成以下签名与注册表供应链步骤：

1. 由发布负责人确定生产注册表、命名空间、不可变保留与访问控制策略。
2. 使用经批准的 KMS、HSM 或 CI 密钥生成正式签名，并按规定上传透明日志或采用经批准的签名配置。
3. 将正式镜像推送至授权注册表，记录不可变 digest，并对该 digest 重新执行 `cosign verify` 与 SBOM/漏洞报告绑定。
4. 将正式签名公钥或证书指纹写入发布变更单，不把本地验证公钥当作生产信任根。

## 发布工程分支全量验收（edc62c7）

在 `edc62c72aa0045d81086d02cce817e4d21a36a4c` 上使用 JDK `25.0.2`、Colima Docker、PostgreSQL 18.6 Testcontainers 执行 `./mvnw -B -ntp clean verify`：

| 项目 | 结果 |
|---|---|
| 被测提交 | `edc62c72aa0045d81086d02cce817e4d21a36a4c` |
| 总测试数 | 78 |
| 失败、错误、跳过 | 0、0、0 |
| PostgreSQL 集成测试 | 48 项 |
| 单元与专项测试 | 30 项 |
| 构建结果 | `BUILD SUCCESS`，总耗时 32.807 秒 |
| 本地 JAR SHA-256 | `743a46367fc0d9ddff96d09d1dfa2980e848272407e109dbff05cf9335f7a6ae` |

可复现构建验证结果：

- 在相同 JDK 25.0.2 下连续执行两次 `./mvnw -B -ntp -q -Dmaven.test.skip=true clean package`，两个 JAR 的 SHA-256 均为 `743a46367fc0d9ddff96d09d1dfa2980e848272407e109dbff05cf9335f7a6ae`，逐字节一致。
- 容器构建阶段使用 Temurin JDK `25.0.4.1+1`。受补丁版本压缩实现差异影响，容器内应用 JAR 的压缩字节哈希与宿主机 JAR 不同；逐项比对 477 个压缩条目的解压内容、CRC、大小和时间戳，差异为 0，证明代码与依赖内容一致。
- 详细摘要见 [verification-summary.json](evidence/release-engineering/verification-summary.json)。

该全量验证对应发布工程分支自身。其他 v0.3 工作流将新增代码和迁移（例如生产配置守卫 V14、个人撤权表 V15 与灾备文件安全改动），它们通过评审后必须在最终合并候选与新镜像摘要上重新执行全量验证与全部隔离演练。

## 生产准入边界

以下项目仍阻止 P8 关闭与正式发布：

1. **正式注册表发布未授权**：当前仅验证本地回环注册表的摘要推送与签名。生产注册表地址、镜像保留策略、访问控制和发布窗口需要明确授权。
2. **生产签名信任根未建立**：本地验证私钥是一次性密钥，不能作为生产信任根。正式密钥必须由 KMS/HSM 或受控 CI 管理，并具备轮换、吊销和审计记录。
3. **透明日志与正式验签策略未确定**：本次离线验签跳过 Rekor 与时间戳检查。生产发布需要决定上传透明日志或采用经安全负责人批准的签名策略。
4. **残留 MEDIUM/LOW 风险未接受**：最终镜像 43 项 MEDIUM 与 5 项 LOW 在 Ubuntu 24.04 仓库当前无修复版本，需安全负责人书面风险接受并设置持续扫描与漏洞响应流程。
5. **目标环境验证未完成**：P1 目标 IdP、P2 真实模型质量与费用、P3 容量与长稳、P4 目标监控告警、P5 定时备份/PITR/异地加密、P6 真实恶意样本与内核级隔离、P7 目标部署配置实测均未由最终候选完成。
6. **独立分支不含 P1 至 P7 功能（统一 RC1 已补齐）**：本分支历史证据不包含其他工作流改动。统一候选 `6ad0dda` 已合入并通过全量复验，正式发布前仍须冻结最终候选并按发布授权流程重新绑定新提交和新摘要。
7. **正式发布授权未获得**：用户尚未授权创建正式版本标签、推送生产注册表或执行生产发布。

满足上述条件并取得用户明确发布授权后，方可按[发布与回滚手册](../operations/release-and-rollback.md)执行正式发布。

## 相关文档

- [发布候选验收与 Go/No-Go](../release-readiness.md)
- [发布与回滚手册](../operations/release-and-rollback.md)
- [开源合规与依赖证明](../compliance/README.md)
- [镜像级 SBOM 与许可证清单](../compliance/images/README.md)
- [工程进度与下一步](../progress.md)
