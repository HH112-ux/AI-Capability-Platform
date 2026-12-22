# 第三方开源组件声明

> 本文件由 `scripts/generate-compliance.sh` 自动生成，请勿手工修改。
> 更新 Maven 依赖后应重新生成并审阅差异；工程清单不构成法律意见。

- 依赖快照时间（UTC）：`2026-12-22T07:29:21Z`
- 项目：`io.github.hh112ux:ai-capability-platform:0.4.0-SNAPSHOT`
- 覆盖范围：198 个第三方 Maven 组件，其中直接依赖 20 个、传递依赖 178 个。
- Maven 作用域：compile 150 个、runtime 9 个、test 39 个。
- 本项目自身采用 [MIT 许可证](LICENSE)，版权署名为 Caspian；第三方组件适用各自许可证。

## 范围说明

- 许可证来自 Maven 解析出的实际版本、组件 POM 元数据和 CycloneDX 插件结果；本表保留多许可证声明，不擅自替上游选择许可。
- CycloneDX 组件中的 `scope: required` 表示依赖不是可选的；Maven 的实际 `compile`、`runtime`、`test` 作用域记录在组件属性 `platform.maven.scopes` 和本清单中。
- 不包含本项目自身、Maven 构建插件、Docker 镜像及其操作系统包、PostgreSQL 扩展、外部模型/IdP 服务，也不覆盖所有已重打包 jar 的逐类扫描。
- 对已发布内嵌许可元数据的 jar 做了人工补充复核，见“嵌入组件人工复核”；机器可读结果同时写入 `docs/compliance/dependency-licenses.json`。

## 许可证分布

同一组件声明多个许可证时会在每个许可证下各计一次，因此合计可能大于组件总数。

| SPDX 标识 | 组件数 | 许可证参考 |
|---|---:|---|
| `Apache-2.0` | 167 | [许可证文本或说明](https://www.apache.org/licenses/LICENSE-2.0) |
| `BSD-2-Clause` | 2 | [许可证文本或说明](https://spdx.org/licenses/BSD-2-Clause.html) |
| `BSD-3-Clause` | 8 | [许可证文本或说明](https://spdx.org/licenses/BSD-3-Clause.html) |
| `CC0-1.0` | 1 | [许可证文本或说明](https://creativecommons.org/publicdomain/zero/1.0/) |
| `EPL-2.0` | 9 | [许可证文本或说明](https://www.eclipse.org/legal/epl-2.0/) |
| `GPL-2.0-with-classpath-exception` | 1 | [许可证文本或说明](https://www.gnu.org/software/classpath/license.html) |
| `LGPL-2.1-only` | 2 | [许可证文本或说明](https://www.gnu.org/licenses/old-licenses/lgpl-2.1-standalone.html) |
| `LGPL-2.1-or-later` | 1 | [许可证文本或说明](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html) |
| `MIT` | 12 | [许可证文本或说明](https://opensource.org/license/mit/) |
| `MIT-0` | 1 | [许可证文本或说明](https://spdx.org/licenses/MIT-0.html) |

## 需复核的非宽松或多许可证项

| Maven 坐标 | Maven 作用域 | 直接依赖 | 声明许可证 | 复核提示 |
|---|---|---|---|---|
| `ch.qos.logback:logback-classic:1.6.8` | `compile` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0/)、[`LGPL-2.1-only`](https://www.gnu.org/licenses/old-licenses/lgpl-2.1-standalone.html) | Maven POM 声明多个许可证；未核对上游适用关系前，不推定是任选其一还是分别适用于不同代码部分。分发或重组前需核对所选许可证、版权与来源提供义务及链接或分发方式。 |
| `ch.qos.logback:logback-core:1.6.8` | `compile` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0/)、[`LGPL-2.1-only`](https://www.gnu.org/licenses/old-licenses/lgpl-2.1-standalone.html) | Maven POM 声明多个许可证；未核对上游适用关系前，不推定是任选其一还是分别适用于不同代码部分。分发或重组前需核对所选许可证、版权与来源提供义务及链接或分发方式。 |
| `com.tngtech.archunit:archunit:1.5.1` | `test` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0)、[`BSD-3-Clause`](https://spdx.org/licenses/BSD-3-Clause.html) | Maven POM 声明多个许可证；未核对上游适用关系前，不推定是任选其一还是分别适用于不同代码部分。仅 test 作用域；需确认最终运行制品不包含该依赖。 |
| `jakarta.annotation:jakarta.annotation-api:3.0.0` | `compile` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0/)、[`GPL-2.0-with-classpath-exception`](https://www.gnu.org/software/classpath/license.html) | Maven POM 声明多个许可证；未核对上游适用关系前，不推定是任选其一还是分别适用于不同代码部分。分发或重组前需核对所选许可证、版权与来源提供义务及链接或分发方式。 |
| `net.java.dev.jna:jna:5.18.1` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0)、[`LGPL-2.1-or-later`](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html) | Maven POM 声明多个许可证；未核对上游适用关系前，不推定是任选其一还是分别适用于不同代码部分。分发或重组前需核对所选许可证、版权与来源提供义务及链接或分发方式。仅 test 作用域；需确认最终运行制品不包含该依赖。 |
| `org.hdrhistogram:HdrHistogram:2.2.2` | `runtime` | 否 | [`BSD-2-Clause`](https://spdx.org/licenses/BSD-2-Clause.html)、[`CC0-1.0`](https://creativecommons.org/publicdomain/zero/1.0/) | Maven POM 声明多个许可证；未核对上游适用关系前，不推定是任选其一还是分别适用于不同代码部分。 |
| `org.junit.jupiter:junit-jupiter-api:6.1.3` | `test` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0/) | 分发或重组前需核对所选许可证、版权与来源提供义务及链接或分发方式。仅 test 作用域；需确认最终运行制品不包含该依赖。 |
| `org.junit.jupiter:junit-jupiter-engine:6.1.3` | `test` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0/) | 分发或重组前需核对所选许可证、版权与来源提供义务及链接或分发方式。仅 test 作用域；需确认最终运行制品不包含该依赖。 |
| `org.junit.jupiter:junit-jupiter-params:6.1.3` | `test` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0/) | 分发或重组前需核对所选许可证、版权与来源提供义务及链接或分发方式。仅 test 作用域；需确认最终运行制品不包含该依赖。 |
| `org.junit.jupiter:junit-jupiter:6.1.3` | `test` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0/) | 分发或重组前需核对所选许可证、版权与来源提供义务及链接或分发方式。仅 test 作用域；需确认最终运行制品不包含该依赖。 |
| `org.junit.platform:junit-platform-commons:6.1.3` | `test` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0/) | 分发或重组前需核对所选许可证、版权与来源提供义务及链接或分发方式。仅 test 作用域；需确认最终运行制品不包含该依赖。 |
| `org.junit.platform:junit-platform-engine:6.1.3` | `test` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0/) | 分发或重组前需核对所选许可证、版权与来源提供义务及链接或分发方式。仅 test 作用域；需确认最终运行制品不包含该依赖。 |

## SPDX 标识校正

以下旧 POM 元数据没有准确的 SPDX 标识。生成器仅在记录依据后校正，原始值与依据保留在机器可读清单中。

| Maven 坐标 | 原始插件结果 | 校正结果 | 依据 |
|---|---|---|---|
| `com.tngtech.archunit:archunit:1.5.1` | `Apache-2.0`, `BSD-4-Clause` | `Apache-2.0`, `BSD-3-Clause` | ArchUnit POM 声明 Apache-2.0 及指向 ASM 的 BSD 许可证；https://asm.ow2.io/license.html 明确为三条款 BSD 许可证。 |
| `org.antlr:ST4:4.3.4` | `BSD-4-Clause` | `BSD-3-Clause` | CycloneDX 将旧 POM URL 映射为 BSD-4-Clause，但 ST4 4.3.4 源码文件头包含三条款 BSD 文本，且 POM URL http://www.antlr.org/license.html 指向三条款 BSD 许可证。 |
| `org.antlr:antlr-runtime:3.5.3` | `BSD licence` | `BSD-3-Clause` | Maven POM 仅声明 'BSD licence'；antlr-runtime 3.5.3 源码文件头包含三条款 BSD 文本，https://www.antlr.org/license.html 亦声明三条款 BSD 许可证。 |

## 嵌入组件人工复核

这些代码随宿主 jar 重打包，不出现在 Maven 依赖树中。复核针对当前快照；升级宿主组件后必须重新检查 jar 内的许可文件。

### `org.postgresql:postgresql:42.7.15`（Maven 作用域：`runtime`；已核对）

- `com.ongres.scram:scram-client:3.2`：BSD-2-Clause。证据：`META-INF/licenses/com.ongres.scram/scram-client-3.2/META-INF/LICENSE`
- `com.ongres.scram:scram-common:3.2`：BSD-2-Clause。证据：`META-INF/licenses/com.ongres.scram/scram-common-3.2/META-INF/LICENSE`
- `com.ongres.stringprep:saslprep:2.2`：BSD-2-Clause。证据：`META-INF/licenses/com.ongres.stringprep/saslprep-2.2/META-INF/LICENSE`
- `com.ongres.stringprep:stringprep:2.2`：BSD-2-Clause。证据：`META-INF/licenses/com.ongres.stringprep/stringprep-2.2/META-INF/LICENSE`

### `com.github.docker-java:docker-java-transport-zerodep:3.7.1`（Maven 作用域：`test`；已核对）

- `org.apache.httpcomponents.client5:httpclient5:5.5.1`：Apache-2.0。证据：`内嵌 META-INF/maven 坐标、重定位类包及 META-INF/NOTICE`
- `org.apache.httpcomponents.core5:httpcore5:5.3.6`：Apache-2.0。证据：`内嵌 META-INF/maven 坐标、重定位类包及 META-INF/NOTICE`
- `org.apache.httpcomponents.core5:httpcore5-h2:5.3.6`：Apache-2.0。证据：`内嵌 META-INF/maven 坐标、重定位类包及 META-INF/NOTICE`

### `org.testcontainers:testcontainers:2.0.5`（Maven 作用域：`test`；存在冲突或缺失，需在分发前复核）

- `shaded FastDoubleParser classes`：嵌入声明相互冲突。证据：`META-INF/FastDoubleParser-LICENSE 为 Apache-2.0；META-INF/FastDoubleParser-NOTICE 称采用 MIT 并提及 BSL 派生部分；META-INF/thirdparty-LICENSE 含 MIT 与 BSD-2-Clause 文本。`
- `shaded BouncyCastle classes`：未见可读纯文本许可证文件。证据：`jar 中存在 org/testcontainers/shaded/org/bouncycastle/** 类，但未发现可读的 BouncyCastle 纯文本许可证资源。`

## Maven 组件清单

| Maven 坐标 | Maven 作用域 | 直接依赖 | 声明许可证 | 上游 POM |
|---|---|---|---|---|
| `ch.qos.logback:logback-classic:1.6.8` | `compile` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0)、[`LGPL-2.1-only`](https://www.gnu.org/licenses/old-licenses/lgpl-2.1-standalone.html) | [POM](https://repo.maven.apache.org/maven2/ch/qos/logback/logback-classic/1.6.8/logback-classic-1.6.8.pom) |
| `ch.qos.logback:logback-core:1.6.8` | `compile` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0)、[`LGPL-2.1-only`](https://www.gnu.org/licenses/old-licenses/lgpl-2.1-standalone.html) | [POM](https://repo.maven.apache.org/maven2/ch/qos/logback/logback-core/1.6.8/logback-core-1.6.8.pom) |
| `com.ethlo.time:itu:1.17.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/ethlo/time/itu/1.17.0/itu-1.17.0.pom) |
| `com.fasterxml.jackson.core:jackson-annotations:2.21` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/fasterxml/jackson/core/jackson-annotations/2.21/jackson-annotations-2.21.pom) |
| `com.fasterxml.jackson.core:jackson-core:2.21.9` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/fasterxml/jackson/core/jackson-core/2.21.9/jackson-core-2.21.9.pom) |
| `com.fasterxml.jackson.core:jackson-databind:2.21.9` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/fasterxml/jackson/core/jackson-databind/2.21.9/jackson-databind-2.21.9.pom) |
| `com.fasterxml.jackson.datatype:jackson-datatype-jdk8:2.21.9` | `runtime` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/fasterxml/jackson/datatype/jackson-datatype-jdk8/2.21.9/jackson-datatype-jdk8-2.21.9.pom) |
| `com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.21.9` | `runtime` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/fasterxml/jackson/datatype/jackson-datatype-jsr310/2.21.9/jackson-datatype-jsr310-2.21.9.pom) |
| `com.fasterxml.jackson.module:jackson-module-kotlin:2.21.9` | `runtime` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/fasterxml/jackson/module/jackson-module-kotlin/2.21.9/jackson-module-kotlin-2.21.9.pom) |
| `com.fasterxml:classmate:1.8.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/fasterxml/classmate/1.8.0/classmate-1.8.0.pom) |
| `com.github.docker-java:docker-java-api:3.7.1` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/github/docker-java/docker-java-api/3.7.1/docker-java-api-3.7.1.pom) |
| `com.github.docker-java:docker-java-transport-zerodep:3.7.1` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/github/docker-java/docker-java-transport-zerodep/3.7.1/docker-java-transport-zerodep-3.7.1.pom) |
| `com.github.docker-java:docker-java-transport:3.7.1` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/github/docker-java/docker-java-transport/3.7.1/docker-java-transport-3.7.1.pom) |
| `com.github.victools:jsonschema-generator:5.0.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/github/victools/jsonschema-generator/5.0.0/jsonschema-generator-5.0.0.pom) |
| `com.github.victools:jsonschema-module-jackson:5.0.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/github/victools/jsonschema-module-jackson/5.0.0/jsonschema-module-jackson-5.0.0.pom) |
| `com.github.victools:jsonschema-module-swagger-2:5.0.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/github/victools/jsonschema-module-swagger-2/5.0.0/jsonschema-module-swagger-2-5.0.0.pom) |
| `com.google.errorprone:error_prone_annotations:2.33.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/google/errorprone/error_prone_annotations/2.33.0/error_prone_annotations-2.33.0.pom) |
| `com.jayway.jsonpath:json-path:3.0.0` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/jayway/jsonpath/json-path/3.0.0/json-path-3.0.0.pom) |
| `com.knuddels:jtokkit:1.1.0` | `compile` | 否 | [`MIT`](https://opensource.org/license/mit/) | [POM](https://repo.maven.apache.org/maven2/com/knuddels/jtokkit/1.1.0/jtokkit-1.1.0.pom) |
| `com.networknt:json-schema-validator:3.0.9` | `compile` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/networknt/json-schema-validator/3.0.9/json-schema-validator-3.0.9.pom) |
| `com.nimbusds:nimbus-jose-jwt:10.9.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/nimbusds/nimbus-jose-jwt/10.9.1/nimbus-jose-jwt-10.9.1.pom) |
| `com.openai:openai-java-core:4.101.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/openai/openai-java-core/4.101.0/openai-java-core-4.101.0.pom) |
| `com.squareup.okhttp3:okhttp:4.12.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/squareup/okhttp3/okhttp/4.12.0/okhttp-4.12.0.pom) |
| `com.squareup.okio:okio-jvm:3.6.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/squareup/okio/okio-jvm/3.6.0/okio-jvm-3.6.0.pom) |
| `com.squareup.okio:okio:3.6.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/squareup/okio/okio/3.6.0/okio-3.6.0.pom) |
| `com.tngtech.archunit:archunit:1.5.1` | `test` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0)、[`BSD-3-Clause`](https://spdx.org/licenses/BSD-3-Clause.html) | [POM](https://repo.maven.apache.org/maven2/com/tngtech/archunit/archunit/1.5.1/archunit-1.5.1.pom) |
| `com.vaadin.external.google:android-json:0.0.20131108.vaadin1` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.pom) |
| `com.zaxxer:HikariCP:7.1.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/zaxxer/HikariCP/7.1.0/HikariCP-7.1.0.pom) |
| `com.zaxxer:SparseBitSet:1.3` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/com/zaxxer/SparseBitSet/1.3/SparseBitSet-1.3.pom) |
| `commons-codec:commons-codec:1.22.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/commons-codec/commons-codec/1.22.1/commons-codec-1.22.1.pom) |
| `commons-io:commons-io:2.22.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/commons-io/commons-io/2.22.0/commons-io-2.22.0.pom) |
| `commons-logging:commons-logging:1.4.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/commons-logging/commons-logging/1.4.0/commons-logging-1.4.0.pom) |
| `io.micrometer:context-propagation:1.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/micrometer/context-propagation/1.2.1/context-propagation-1.2.1.pom) |
| `io.micrometer:micrometer-commons:1.18.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/micrometer/micrometer-commons/1.18.1/micrometer-commons-1.18.1.pom) |
| `io.micrometer:micrometer-core:1.18.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/micrometer/micrometer-core/1.18.1/micrometer-core-1.18.1.pom) |
| `io.micrometer:micrometer-jakarta9:1.18.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/micrometer/micrometer-jakarta9/1.18.1/micrometer-jakarta9-1.18.1.pom) |
| `io.micrometer:micrometer-observation:1.18.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/micrometer/micrometer-observation/1.18.1/micrometer-observation-1.18.1.pom) |
| `io.micrometer:micrometer-registry-prometheus:1.18.1` | `compile` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/micrometer/micrometer-registry-prometheus/1.18.1/micrometer-registry-prometheus-1.18.1.pom) |
| `io.micrometer:micrometer-tracing:1.8.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/micrometer/micrometer-tracing/1.8.1/micrometer-tracing-1.8.1.pom) |
| `io.opentelemetry:opentelemetry-api:1.68.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/opentelemetry/opentelemetry-api/1.68.0/opentelemetry-api-1.68.0.pom) |
| `io.opentelemetry:opentelemetry-common:1.68.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/opentelemetry/opentelemetry-common/1.68.0/opentelemetry-common-1.68.0.pom) |
| `io.opentelemetry:opentelemetry-context:1.68.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/opentelemetry/opentelemetry-context/1.68.0/opentelemetry-context-1.68.0.pom) |
| `io.opentelemetry:opentelemetry-sdk-common:1.68.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/opentelemetry/opentelemetry-sdk-common/1.68.0/opentelemetry-sdk-common-1.68.0.pom) |
| `io.opentelemetry:opentelemetry-sdk-logs:1.68.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/opentelemetry/opentelemetry-sdk-logs/1.68.0/opentelemetry-sdk-logs-1.68.0.pom) |
| `io.opentelemetry:opentelemetry-sdk-metrics:1.68.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/opentelemetry/opentelemetry-sdk-metrics/1.68.0/opentelemetry-sdk-metrics-1.68.0.pom) |
| `io.opentelemetry:opentelemetry-sdk-trace:1.68.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/opentelemetry/opentelemetry-sdk-trace/1.68.0/opentelemetry-sdk-trace-1.68.0.pom) |
| `io.opentelemetry:opentelemetry-sdk:1.68.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/opentelemetry/opentelemetry-sdk/1.68.0/opentelemetry-sdk-1.68.0.pom) |
| `io.projectreactor:reactor-core:3.9.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/projectreactor/reactor-core/3.9.1/reactor-core-3.9.1.pom) |
| `io.prometheus:prometheus-metrics-config:1.10.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/prometheus/prometheus-metrics-config/1.10.0/prometheus-metrics-config-1.10.0.pom) |
| `io.prometheus:prometheus-metrics-core:1.10.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/prometheus/prometheus-metrics-core/1.10.0/prometheus-metrics-core-1.10.0.pom) |
| `io.prometheus:prometheus-metrics-exposition-formats:1.10.0` | `runtime` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/prometheus/prometheus-metrics-exposition-formats/1.10.0/prometheus-metrics-exposition-formats-1.10.0.pom) |
| `io.prometheus:prometheus-metrics-exposition-textformats:1.10.0` | `runtime` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/prometheus/prometheus-metrics-exposition-textformats/1.10.0/prometheus-metrics-exposition-textformats-1.10.0.pom) |
| `io.prometheus:prometheus-metrics-model:1.10.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/prometheus/prometheus-metrics-model/1.10.0/prometheus-metrics-model-1.10.0.pom) |
| `io.prometheus:prometheus-metrics-tracer-common:1.10.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/prometheus/prometheus-metrics-tracer-common/1.10.0/prometheus-metrics-tracer-common-1.10.0.pom) |
| `io.swagger.core.v3:swagger-annotations-jakarta:2.2.38` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/swagger/core/v3/swagger-annotations-jakarta/2.2.38/swagger-annotations-jakarta-2.2.38.pom) |
| `io.swagger.core.v3:swagger-annotations:2.2.31` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/swagger/core/v3/swagger-annotations/2.2.31/swagger-annotations-2.2.31.pom) |
| `io.swagger.core.v3:swagger-core:3.0.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/swagger/core/v3/swagger-core/3.0.0/swagger-core-3.0.0.pom) |
| `io.swagger.core.v3:swagger-models:3.0.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/io/swagger/core/v3/swagger-models/3.0.0/swagger-models-3.0.0.pom) |
| `jakarta.activation:jakarta.activation-api:2.1.4` | `compile` | 否 | [`BSD-3-Clause`](https://spdx.org/licenses/BSD-3-Clause.html) | [POM](https://repo.maven.apache.org/maven2/jakarta/activation/jakarta.activation-api/2.1.4/jakarta.activation-api-2.1.4.pom) |
| `jakarta.annotation:jakarta.annotation-api:3.0.0` | `compile` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0/)、[`GPL-2.0-with-classpath-exception`](https://www.gnu.org/software/classpath/license.html) | [POM](https://repo.maven.apache.org/maven2/jakarta/annotation/jakarta.annotation-api/3.0.0/jakarta.annotation-api-3.0.0.pom) |
| `jakarta.validation:jakarta.validation-api:3.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/jakarta/validation/jakarta.validation-api/3.1.1/jakarta.validation-api-3.1.1.pom) |
| `jakarta.xml.bind:jakarta.xml.bind-api:4.0.5` | `compile` | 否 | [`BSD-3-Clause`](https://spdx.org/licenses/BSD-3-Clause.html) | [POM](https://repo.maven.apache.org/maven2/jakarta/xml/bind/jakarta.xml.bind-api/4.0.5/jakarta.xml.bind-api-4.0.5.pom) |
| `net.bytebuddy:byte-buddy-agent:1.18.17` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/net/bytebuddy/byte-buddy-agent/1.18.17/byte-buddy-agent-1.18.17.pom) |
| `net.bytebuddy:byte-buddy:1.18.17` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/net/bytebuddy/byte-buddy/1.18.17/byte-buddy-1.18.17.pom) |
| `net.java.dev.jna:jna:5.18.1` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0)、[`LGPL-2.1-or-later`](https://www.gnu.org/licenses/old-licenses/lgpl-2.1-standalone.html) | [POM](https://repo.maven.apache.org/maven2/net/java/dev/jna/jna/5.18.1/jna-5.18.1.pom) |
| `net.minidev:accessors-smart:2.6.1` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/net/minidev/accessors-smart/2.6.1/accessors-smart-2.6.1.pom) |
| `net.minidev:json-smart:2.6.1` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/net/minidev/json-smart/2.6.1/json-smart-2.6.1.pom) |
| `org.antlr:ST4:4.3.4` | `compile` | 否 | [`BSD-3-Clause`](https://spdx.org/licenses/BSD-3-Clause.html) | [POM](https://repo.maven.apache.org/maven2/org/antlr/ST4/4.3.4/ST4-4.3.4.pom) |
| `org.antlr:antlr-runtime:3.5.3` | `compile` | 否 | [`BSD-3-Clause`](https://spdx.org/licenses/BSD-3-Clause.html) | [POM](https://repo.maven.apache.org/maven2/org/antlr/antlr-runtime/3.5.3/antlr-runtime-3.5.3.pom) |
| `org.antlr:antlr4-runtime:4.13.1` | `compile` | 否 | [`BSD-3-Clause`](https://opensource.org/licenses/BSD-3-Clause) | [POM](https://repo.maven.apache.org/maven2/org/antlr/antlr4-runtime/4.13.1/antlr4-runtime-4.13.1.pom) |
| `org.apache.commons:commons-collections4:4.6.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/apache/commons/commons-collections4/4.6.0/commons-collections4-4.6.0.pom) |
| `org.apache.commons:commons-compress:1.28.0` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/apache/commons/commons-compress/1.28.0/commons-compress-1.28.0.pom) |
| `org.apache.commons:commons-lang3:3.21.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/apache/commons/commons-lang3/3.21.0/commons-lang3-3.21.0.pom) |
| `org.apache.commons:commons-math3:3.6.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/apache/commons/commons-math3/3.6.1/commons-math3-3.6.1.pom) |
| `org.apache.logging.log4j:log4j-api:2.26.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/apache/logging/log4j/log4j-api/2.26.1/log4j-api-2.26.1.pom) |
| `org.apache.logging.log4j:log4j-to-slf4j:2.26.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/apache/logging/log4j/log4j-to-slf4j/2.26.1/log4j-to-slf4j-2.26.1.pom) |
| `org.apache.pdfbox:fontbox:3.0.8` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/apache/pdfbox/fontbox/3.0.8/fontbox-3.0.8.pom) |
| `org.apache.pdfbox:pdfbox-io:3.0.8` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/apache/pdfbox/pdfbox-io/3.0.8/pdfbox-io-3.0.8.pom) |
| `org.apache.pdfbox:pdfbox:3.0.8` | `compile` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/apache/pdfbox/pdfbox/3.0.8/pdfbox-3.0.8.pom) |
| `org.apache.poi:poi-scratchpad:6.0.1` | `compile` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/apache/poi/poi-scratchpad/6.0.1/poi-scratchpad-6.0.1.pom) |
| `org.apache.poi:poi:6.0.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/apache/poi/poi/6.0.1/poi-6.0.1.pom) |
| `org.apache.tomcat.embed:tomcat-embed-core:11.0.30` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/apache/tomcat/embed/tomcat-embed-core/11.0.30/tomcat-embed-core-11.0.30.pom) |
| `org.apache.tomcat.embed:tomcat-embed-el:11.0.30` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/apache/tomcat/embed/tomcat-embed-el/11.0.30/tomcat-embed-el-11.0.30.pom) |
| `org.apache.tomcat.embed:tomcat-embed-websocket:11.0.30` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/apache/tomcat/embed/tomcat-embed-websocket/11.0.30/tomcat-embed-websocket-11.0.30.pom) |
| `org.apiguardian:apiguardian-api:1.1.2` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/apiguardian/apiguardian-api/1.1.2/apiguardian-api-1.1.2.pom) |
| `org.assertj:assertj-core:3.27.7` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/assertj/assertj-core/3.27.7/assertj-core-3.27.7.pom) |
| `org.awaitility:awaitility:4.3.0` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/awaitility/awaitility/4.3.0/awaitility-4.3.0.pom) |
| `org.checkerframework:checker-qual:3.55.1` | `runtime` | 否 | [`MIT`](https://opensource.org/license/mit/) | [POM](https://repo.maven.apache.org/maven2/org/checkerframework/checker-qual/3.55.1/checker-qual-3.55.1.pom) |
| `org.flywaydb:flyway-core:12.11.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/flywaydb/flyway-core/12.11.0/flyway-core-12.11.0.pom) |
| `org.flywaydb:flyway-database-postgresql:12.11.0` | `compile` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/flywaydb/flyway-database-postgresql/12.11.0/flyway-database-postgresql-12.11.0.pom) |
| `org.hamcrest:hamcrest:3.0` | `test` | 否 | [`BSD-3-Clause`](https://opensource.org/licenses/BSD-3-Clause) | [POM](https://repo.maven.apache.org/maven2/org/hamcrest/hamcrest/3.0/hamcrest-3.0.pom) |
| `org.hdrhistogram:HdrHistogram:2.2.2` | `runtime` | 否 | [`BSD-2-Clause`](https://opensource.org/licenses/BSD-2-Clause)、[`CC0-1.0`](https://creativecommons.org/publicdomain/zero/1.0/) | [POM](https://repo.maven.apache.org/maven2/org/hdrhistogram/HdrHistogram/2.2.2/HdrHistogram-2.2.2.pom) |
| `org.hibernate.validator:hibernate-validator:9.1.6.Final` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/hibernate/validator/hibernate-validator/9.1.6.Final/hibernate-validator-9.1.6.Final.pom) |
| `org.jboss.logging:jboss-logging:3.6.3.Final` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/jboss/logging/jboss-logging/3.6.3.Final/jboss-logging-3.6.3.Final.pom) |
| `org.jetbrains.kotlin:kotlin-reflect:2.4.21` | `runtime` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-reflect/2.4.21/kotlin-reflect-2.4.21.pom) |
| `org.jetbrains.kotlin:kotlin-stdlib-common:1.9.10` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-stdlib-common/1.9.10/kotlin-stdlib-common-1.9.10.pom) |
| `org.jetbrains.kotlin:kotlin-stdlib-jdk7:2.4.21` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-stdlib-jdk7/2.4.21/kotlin-stdlib-jdk7-2.4.21.pom) |
| `org.jetbrains.kotlin:kotlin-stdlib-jdk8:2.4.21` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-stdlib-jdk8/2.4.21/kotlin-stdlib-jdk8-2.4.21.pom) |
| `org.jetbrains.kotlin:kotlin-stdlib:2.4.21` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.4.21/kotlin-stdlib-2.4.21.pom) |
| `org.jetbrains:annotations:17.0.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/jetbrains/annotations/17.0.0/annotations-17.0.0.pom) |
| `org.jspecify:jspecify:1.0.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/jspecify/jspecify/1.0.1/jspecify-1.0.1.pom) |
| `org.junit.jupiter:junit-jupiter-api:6.1.3` | `test` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0/) | [POM](https://repo.maven.apache.org/maven2/org/junit/jupiter/junit-jupiter-api/6.1.3/junit-jupiter-api-6.1.3.pom) |
| `org.junit.jupiter:junit-jupiter-engine:6.1.3` | `test` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0/) | [POM](https://repo.maven.apache.org/maven2/org/junit/jupiter/junit-jupiter-engine/6.1.3/junit-jupiter-engine-6.1.3.pom) |
| `org.junit.jupiter:junit-jupiter-params:6.1.3` | `test` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0/) | [POM](https://repo.maven.apache.org/maven2/org/junit/jupiter/junit-jupiter-params/6.1.3/junit-jupiter-params-6.1.3.pom) |
| `org.junit.jupiter:junit-jupiter:6.1.3` | `test` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0/) | [POM](https://repo.maven.apache.org/maven2/org/junit/jupiter/junit-jupiter/6.1.3/junit-jupiter-6.1.3.pom) |
| `org.junit.platform:junit-platform-commons:6.1.3` | `test` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0/) | [POM](https://repo.maven.apache.org/maven2/org/junit/platform/junit-platform-commons/6.1.3/junit-platform-commons-6.1.3.pom) |
| `org.junit.platform:junit-platform-engine:6.1.3` | `test` | 否 | [`EPL-2.0`](https://www.eclipse.org/legal/epl-2.0/) | [POM](https://repo.maven.apache.org/maven2/org/junit/platform/junit-platform-engine/6.1.3/junit-platform-engine-6.1.3.pom) |
| `org.mockito:mockito-core:5.24.0` | `test` | 否 | [`MIT`](https://opensource.org/license/mit/) | [POM](https://repo.maven.apache.org/maven2/org/mockito/mockito-core/5.24.0/mockito-core-5.24.0.pom) |
| `org.mockito:mockito-junit-jupiter:5.24.0` | `test` | 否 | [`MIT`](https://opensource.org/license/mit/) | [POM](https://repo.maven.apache.org/maven2/org/mockito/mockito-junit-jupiter/5.24.0/mockito-junit-jupiter-5.24.0.pom) |
| `org.objenesis:objenesis:3.3` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/objenesis/objenesis/3.3/objenesis-3.3.pom) |
| `org.opentest4j:opentest4j:1.3.0` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/opentest4j/opentest4j/1.3.0/opentest4j-1.3.0.pom) |
| `org.ow2.asm:asm:9.11.1` | `test` | 否 | [`BSD-3-Clause`](https://opensource.org/licenses/BSD-3-Clause) | [POM](https://repo.maven.apache.org/maven2/org/ow2/asm/asm/9.11.1/asm-9.11.1.pom) |
| `org.postgresql:postgresql:42.7.15` | `runtime` | 是 | [`BSD-2-Clause`](https://opensource.org/licenses/BSD-2-Clause) | [POM](https://repo.maven.apache.org/maven2/org/postgresql/postgresql/42.7.15/postgresql-42.7.15.pom) |
| `org.reactivestreams:reactive-streams:1.0.4` | `compile` | 否 | [`MIT-0`](https://github.com/aws/mit-0) | [POM](https://repo.maven.apache.org/maven2/org/reactivestreams/reactive-streams/1.0.4/reactive-streams-1.0.4.pom) |
| `org.rnorth.duct-tape:duct-tape:1.0.8` | `test` | 否 | [`MIT`](https://opensource.org/license/mit/) | [POM](https://repo.maven.apache.org/maven2/org/rnorth/duct-tape/duct-tape/1.0.8/duct-tape-1.0.8.pom) |
| `org.skyscreamer:jsonassert:1.5.3` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/skyscreamer/jsonassert/1.5.3/jsonassert-1.5.3.pom) |
| `org.slf4j:jul-to-slf4j:2.0.20` | `compile` | 否 | [`MIT`](https://opensource.org/license/mit/) | [POM](https://repo.maven.apache.org/maven2/org/slf4j/jul-to-slf4j/2.0.20/jul-to-slf4j-2.0.20.pom) |
| `org.slf4j:slf4j-api:2.0.20` | `compile` | 否 | [`MIT`](https://opensource.org/license/mit/) | [POM](https://repo.maven.apache.org/maven2/org/slf4j/slf4j-api/2.0.20/slf4j-api-2.0.20.pom) |
| `org.snakeyaml:snakeyaml-engine:3.0.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/snakeyaml/snakeyaml-engine/3.0.1/snakeyaml-engine-3.0.1.pom) |
| `org.springdoc:springdoc-openapi-starter-common:3.3.0` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springdoc/springdoc-openapi-starter-common/3.3.0/springdoc-openapi-starter-common-3.3.0.pom) |
| `org.springdoc:springdoc-openapi-starter-webmvc-api:3.3.0` | `compile` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springdoc/springdoc-openapi-starter-webmvc-api/3.3.0/springdoc-openapi-starter-webmvc-api-3.3.0.pom) |
| `org.springframework.ai:spring-ai-commons:2.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/ai/spring-ai-commons/2.1.1/spring-ai-commons-2.1.1.pom) |
| `org.springframework.ai:spring-ai-model:2.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/ai/spring-ai-model/2.1.1/spring-ai-model-2.1.1.pom) |
| `org.springframework.ai:spring-ai-ollama:2.1.1` | `compile` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/ai/spring-ai-ollama/2.1.1/spring-ai-ollama-2.1.1.pom) |
| `org.springframework.ai:spring-ai-openai:2.1.1` | `compile` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/ai/spring-ai-openai/2.1.1/spring-ai-openai-2.1.1.pom) |
| `org.springframework.ai:spring-ai-retry:2.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/ai/spring-ai-retry/2.1.1/spring-ai-retry-2.1.1.pom) |
| `org.springframework.ai:spring-ai-systemone:2.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/ai/spring-ai-systemone/2.1.1/spring-ai-systemone-2.1.1.pom) |
| `org.springframework.ai:spring-ai-template-st:2.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/ai/spring-ai-template-st/2.1.1/spring-ai-template-st-2.1.1.pom) |
| `org.springframework.boot:spring-boot-actuator-autoconfigure:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-actuator-autoconfigure/4.2.1/spring-boot-actuator-autoconfigure-4.2.1.pom) |
| `org.springframework.boot:spring-boot-actuator:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-actuator/4.2.1/spring-boot-actuator-4.2.1.pom) |
| `org.springframework.boot:spring-boot-autoconfigure:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-autoconfigure/4.2.1/spring-boot-autoconfigure-4.2.1.pom) |
| `org.springframework.boot:spring-boot-flyway:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-flyway/4.2.1/spring-boot-flyway-4.2.1.pom) |
| `org.springframework.boot:spring-boot-health:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-health/4.2.1/spring-boot-health-4.2.1.pom) |
| `org.springframework.boot:spring-boot-http-converter:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-http-converter/4.2.1/spring-boot-http-converter-4.2.1.pom) |
| `org.springframework.boot:spring-boot-jackson:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-jackson/4.2.1/spring-boot-jackson-4.2.1.pom) |
| `org.springframework.boot:spring-boot-jdbc:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-jdbc/4.2.1/spring-boot-jdbc-4.2.1.pom) |
| `org.springframework.boot:spring-boot-micrometer-metrics:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-micrometer-metrics/4.2.1/spring-boot-micrometer-metrics-4.2.1.pom) |
| `org.springframework.boot:spring-boot-micrometer-observation:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-micrometer-observation/4.2.1/spring-boot-micrometer-observation-4.2.1.pom) |
| `org.springframework.boot:spring-boot-micrometer-tracing-opentelemetry:4.2.1` | `compile` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-micrometer-tracing-opentelemetry/4.2.1/spring-boot-micrometer-tracing-opentelemetry-4.2.1.pom) |
| `org.springframework.boot:spring-boot-micrometer-tracing:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-micrometer-tracing/4.2.1/spring-boot-micrometer-tracing-4.2.1.pom) |
| `org.springframework.boot:spring-boot-opentelemetry:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-opentelemetry/4.2.1/spring-boot-opentelemetry-4.2.1.pom) |
| `org.springframework.boot:spring-boot-persistence:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-persistence/4.2.1/spring-boot-persistence-4.2.1.pom) |
| `org.springframework.boot:spring-boot-security-oauth2-resource-server:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-security-oauth2-resource-server/4.2.1/spring-boot-security-oauth2-resource-server-4.2.1.pom) |
| `org.springframework.boot:spring-boot-security:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-security/4.2.1/spring-boot-security-4.2.1.pom) |
| `org.springframework.boot:spring-boot-servlet:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-servlet/4.2.1/spring-boot-servlet-4.2.1.pom) |
| `org.springframework.boot:spring-boot-sql:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-sql/4.2.1/spring-boot-sql-4.2.1.pom) |
| `org.springframework.boot:spring-boot-starter-actuator:4.2.1` | `compile` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-actuator/4.2.1/spring-boot-starter-actuator-4.2.1.pom) |
| `org.springframework.boot:spring-boot-starter-flyway:4.2.1` | `compile` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-flyway/4.2.1/spring-boot-starter-flyway-4.2.1.pom) |
| `org.springframework.boot:spring-boot-starter-jackson:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-jackson/4.2.1/spring-boot-starter-jackson-4.2.1.pom) |
| `org.springframework.boot:spring-boot-starter-jdbc:4.2.1` | `compile` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-jdbc/4.2.1/spring-boot-starter-jdbc-4.2.1.pom) |
| `org.springframework.boot:spring-boot-starter-logging:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-logging/4.2.1/spring-boot-starter-logging-4.2.1.pom) |
| `org.springframework.boot:spring-boot-starter-micrometer-metrics:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-micrometer-metrics/4.2.1/spring-boot-starter-micrometer-metrics-4.2.1.pom) |
| `org.springframework.boot:spring-boot-starter-security-oauth2-resource-server:4.2.1` | `compile` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-security-oauth2-resource-server/4.2.1/spring-boot-starter-security-oauth2-resource-server-4.2.1.pom) |
| `org.springframework.boot:spring-boot-starter-security:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-security/4.2.1/spring-boot-starter-security-4.2.1.pom) |
| `org.springframework.boot:spring-boot-starter-test:4.2.1` | `test` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-test/4.2.1/spring-boot-starter-test-4.2.1.pom) |
| `org.springframework.boot:spring-boot-starter-tomcat-runtime:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-tomcat-runtime/4.2.1/spring-boot-starter-tomcat-runtime-4.2.1.pom) |
| `org.springframework.boot:spring-boot-starter-tomcat:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-tomcat/4.2.1/spring-boot-starter-tomcat-4.2.1.pom) |
| `org.springframework.boot:spring-boot-starter-validation:4.2.1` | `compile` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-validation/4.2.1/spring-boot-starter-validation-4.2.1.pom) |
| `org.springframework.boot:spring-boot-starter-webmvc:4.2.1` | `compile` | 是 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-webmvc/4.2.1/spring-boot-starter-webmvc-4.2.1.pom) |
| `org.springframework.boot:spring-boot-starter:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter/4.2.1/spring-boot-starter-4.2.1.pom) |
| `org.springframework.boot:spring-boot-test-autoconfigure:4.2.1` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-test-autoconfigure/4.2.1/spring-boot-test-autoconfigure-4.2.1.pom) |
| `org.springframework.boot:spring-boot-test:4.2.1` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-test/4.2.1/spring-boot-test-4.2.1.pom) |
| `org.springframework.boot:spring-boot-tomcat:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-tomcat/4.2.1/spring-boot-tomcat-4.2.1.pom) |
| `org.springframework.boot:spring-boot-transaction:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-transaction/4.2.1/spring-boot-transaction-4.2.1.pom) |
| `org.springframework.boot:spring-boot-validation:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-validation/4.2.1/spring-boot-validation-4.2.1.pom) |
| `org.springframework.boot:spring-boot-web-server:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-web-server/4.2.1/spring-boot-web-server-4.2.1.pom) |
| `org.springframework.boot:spring-boot-webmvc:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-webmvc/4.2.1/spring-boot-webmvc-4.2.1.pom) |
| `org.springframework.boot:spring-boot:4.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot/4.2.1/spring-boot-4.2.1.pom) |
| `org.springframework.security:spring-security-config:7.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/security/spring-security-config/7.2.1/spring-security-config-7.2.1.pom) |
| `org.springframework.security:spring-security-core:7.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/security/spring-security-core/7.2.1/spring-security-core-7.2.1.pom) |
| `org.springframework.security:spring-security-crypto:7.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/security/spring-security-crypto/7.2.1/spring-security-crypto-7.2.1.pom) |
| `org.springframework.security:spring-security-oauth2-core:7.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/security/spring-security-oauth2-core/7.2.1/spring-security-oauth2-core-7.2.1.pom) |
| `org.springframework.security:spring-security-oauth2-jose:7.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/security/spring-security-oauth2-jose/7.2.1/spring-security-oauth2-jose-7.2.1.pom) |
| `org.springframework.security:spring-security-oauth2-resource-server:7.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/security/spring-security-oauth2-resource-server/7.2.1/spring-security-oauth2-resource-server-7.2.1.pom) |
| `org.springframework.security:spring-security-web:7.2.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/security/spring-security-web/7.2.1/spring-security-web-7.2.1.pom) |
| `org.springframework:spring-aop:7.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/spring-aop/7.1.1/spring-aop-7.1.1.pom) |
| `org.springframework:spring-beans:7.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/spring-beans/7.1.1/spring-beans-7.1.1.pom) |
| `org.springframework:spring-context-support:7.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/spring-context-support/7.1.1/spring-context-support-7.1.1.pom) |
| `org.springframework:spring-context:7.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/spring-context/7.1.1/spring-context-7.1.1.pom) |
| `org.springframework:spring-core:7.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/spring-core/7.1.1/spring-core-7.1.1.pom) |
| `org.springframework:spring-expression:7.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/spring-expression/7.1.1/spring-expression-7.1.1.pom) |
| `org.springframework:spring-jdbc:7.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/spring-jdbc/7.1.1/spring-jdbc-7.1.1.pom) |
| `org.springframework:spring-messaging:7.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/spring-messaging/7.1.1/spring-messaging-7.1.1.pom) |
| `org.springframework:spring-test:7.1.1` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/spring-test/7.1.1/spring-test-7.1.1.pom) |
| `org.springframework:spring-tx:7.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/spring-tx/7.1.1/spring-tx-7.1.1.pom) |
| `org.springframework:spring-web:7.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/spring-web/7.1.1/spring-web-7.1.1.pom) |
| `org.springframework:spring-webflux:7.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/spring-webflux/7.1.1/spring-webflux-7.1.1.pom) |
| `org.springframework:spring-webmvc:7.1.1` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/springframework/spring-webmvc/7.1.1/spring-webmvc-7.1.1.pom) |
| `org.testcontainers:testcontainers-database-commons:2.0.5` | `test` | 否 | [`MIT`](https://opensource.org/license/mit/) | [POM](https://repo.maven.apache.org/maven2/org/testcontainers/testcontainers-database-commons/2.0.5/testcontainers-database-commons-2.0.5.pom) |
| `org.testcontainers:testcontainers-jdbc:2.0.5` | `test` | 否 | [`MIT`](https://opensource.org/license/mit/) | [POM](https://repo.maven.apache.org/maven2/org/testcontainers/testcontainers-jdbc/2.0.5/testcontainers-jdbc-2.0.5.pom) |
| `org.testcontainers:testcontainers-junit-jupiter:2.0.5` | `test` | 是 | [`MIT`](https://opensource.org/license/mit/) | [POM](https://repo.maven.apache.org/maven2/org/testcontainers/testcontainers-junit-jupiter/2.0.5/testcontainers-junit-jupiter-2.0.5.pom) |
| `org.testcontainers:testcontainers-postgresql:2.0.5` | `test` | 是 | [`MIT`](https://opensource.org/license/mit/) | [POM](https://repo.maven.apache.org/maven2/org/testcontainers/testcontainers-postgresql/2.0.5/testcontainers-postgresql-2.0.5.pom) |
| `org.testcontainers:testcontainers:2.0.5` | `test` | 否 | [`MIT`](https://opensource.org/license/mit/) | [POM](https://repo.maven.apache.org/maven2/org/testcontainers/testcontainers/2.0.5/testcontainers-2.0.5.pom) |
| `org.xmlunit:xmlunit-core:2.14.0` | `test` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/xmlunit/xmlunit-core/2.14.0/xmlunit-core-2.14.0.pom) |
| `org.yaml:snakeyaml:2.7` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/org/yaml/snakeyaml/2.7/snakeyaml-2.7.pom) |
| `tools.jackson.core:jackson-core:3.1.9` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/tools/jackson/core/jackson-core/3.1.9/jackson-core-3.1.9.pom) |
| `tools.jackson.core:jackson-databind:3.1.9` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/tools/jackson/core/jackson-databind/3.1.9/jackson-databind-3.1.9.pom) |
| `tools.jackson.dataformat:jackson-dataformat-yaml:3.1.9` | `compile` | 否 | [`Apache-2.0`](https://www.apache.org/licenses/LICENSE-2.0) | [POM](https://repo.maven.apache.org/maven2/tools/jackson/dataformat/jackson-dataformat-yaml/3.1.9/jackson-dataformat-yaml-3.1.9.pom) |

## 使用边界

- 本清单记录依赖版本和上游声明的工程证据，不替代对具体分发方式的法律评估。
- 构建或发布制品时应保留上游 `LICENSE`、`NOTICE` 及其他随包许可文本；若修改或重打包第三方代码，需重新评审对应义务。
- 发现缺失、冲突或新版本变化时，在合并或发布前更新本清单和 `docs/compliance/README.md`，不要把未解决项静默删除。
