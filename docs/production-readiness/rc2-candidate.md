# v0.3 RC2 统一集成候选与生产预准入报告

本文汇总 `codex/v0.3-rc2-integration` 在 RC1 基线 `codex/v0.3-candidate`（`37878e4`）上集成 RC2 四条工作流后的工程候选验收结果。结论分为两层：受控内部联调与 RC2 工程候选验收 **GO**，正式生产发布保持 **NO-GO**。P1 至 P8 依赖的目标环境、正式供应链信任根、具名负责人评审和明确发布授权仍未关闭，本报告不构成生产放行依据。

## 候选标识

| 项目 | 值 |
|---|---|
| 候选分支 | `codex/v0.3-rc2-integration` |
| 主线基线 | `7a07d78d9867adc56189fed0e76a6a8e49823225`，保持不变 |
| RC1 基线 | `codex/v0.3-candidate` @ `37878e4ef2be34b92ac26e1a5919664c7d39f0fc` |
| 被测应用代码提交（镜像构建） | `e69e052df24dd71ab69b1772ff5bf20c92c6031a` |
| 演练脚本修复提交 | `d883e75`（仅 `dev/check-stability.py` 与 `dev/test_check_stability.py`，不改变应用制品） |
| 应用版本 | `0.3.0`，未创建正式发布标签 |
| 宿主全量验收 JAR SHA-256 | `37a747855c415d7dec91fc4182a3e4b8e6131b0fba640022ee09736586511c09` |
| OCI 本地镜像引用 | `ai-capability-platform:0.3.0-rc2-e69e052` |
| 本地镜像 ID 与单平台 manifest digest | `sha256:a9d83141b97e8b067679079540fb5ab305979e1a6676830f2ddf7195492d1708` |
| 镜像 OCI revision | `e69e052df24dd71ab69b1772ff5bf20c92c6031a` |
| 镜像内应用 JAR SHA-256 | `ee6bc2bcbda5d8764ad737216493ccc40840f338cc66d3e3f5cacca001399b09` |
| 架构与系统 | Linux `arm64`，Ubuntu 24.04，Eclipse Temurin JRE 25 |
| 数据库迁移 | Flyway V1 至 V16（新增 `V16__idp_revocation_event_sync.sql`） |
| 远端 CI | GitHub Actions `CI` run `50968356848`（`26e3d1c`）、run `50968826010`（`6fc3856`）与 run `50972551783`（`539d904`）在远端通过全量 `clean verify` 与许可证/SBOM 一致性检查；首轮 job 耗时 1 分 28 秒 |
| 准入结论 | 工程候选 **GO**；正式生产发布 **NO-GO**；`productionReleaseAuthorized: false` |

宿主 JAR 与镜像内 JAR 的 521 个归档条目在顺序、解压内容、CRC 与大小上一致；归档字节差异来自宿主与镜像构建 JDK 版本的 ZIP 输出，不代表代码或依赖不同。发布与审计需同时绑定两个 JAR SHA-256、提交与 OCI 摘要。

## 集成分支与提交

| 工作流 | 分支 | 分支 HEAD | 主要内容 |
|---|---|---|---|
| 身份撤权同步 | `codex/v0.3-idp-sync` | `ed630e85d1331db96ccc1157bdc1d05fc0b35355` | 签名 Webhook 撤权连接器、V16 追加迁移、幂等/乱序/重放/审计与 JWT/SSE/Worker 专项回归，见 [idp-sync.md](idp-sync.md) |
| 可观测性与长稳 | `codex/v0.3-soak-ops` | `462ba82457bdaff337a4a0861abf52ec8ef5b7ff` | 四类低基数可配置直方图桶、42 条 Prometheus 规则、分档长稳驱动、Prometheus 快照采集与 SLO 报告，见 [stability.md](stability.md) |
| 目标环境预检 | `codex/v0.3-target-preflight` | `e5aa8ebf56a5ddc7478391731951c579c7ddfa56` | 无密目标环境清单预检、参考部署清单与连接预算、生产弱配置拒绝与秘密/日志泄露检查，见 [target-preflight.md](target-preflight.md) |
| RC2 统一门禁 | `codex/v0.3-rc2-release-gate` | `b91ec80827c0eaf03f20c5089fdbde47f544158c` | P1 至 P8 证据汇总器、残留风险接受策略与正式签名策略检查，见 [rc2-release-gate.md](rc2-release-gate.md) |

集成按 idp-sync、soak-ops、target-preflight、release-gate 顺序以 `--no-ff` 合并，唯一冲突为 `docs/progress.md` 章节顺序，保留全部记录。相对 RC1 基线共 38 个文件、新增 6573 行、删除 82 行。

## 统一复验结果

| 验证项 | 结果 |
|---|---|
| `./mvnw -B -ntp clean verify`（JDK 25、隔离 PostgreSQL 18.6） | 152 项通过，0 失败、0 错误、0 跳过，耗时 45.656 秒 |
| Python 契约测试 `python3 -B -m unittest discover -s dev -p 'test_*.py'` | 81 项通过（`d883e75` 新增迁移版本动态断言测试后） |
| `promtool check rules`（Prometheus 2.55.1） | 42 条规则通过（30 条告警、12 条记录规则） |
| Compose 渲染 `dev/check-compose-config.py` | 基础与 4 种覆盖组合共 5 种通过 |
| 容器运行核查 | 进程 `uid=10001 gid=10001`，`/app/application.jar` 可读，`/app` 不可写 |
| `git diff --check` | 通过，无空白错误 |
| 远端 CI（GitHub Actions `CI`） | run `50968356848`（`26e3d1c`）、run `50968826010`（`6fc3856`）与 run `50972551783`（`539d904`）在远端 Ubuntu 环境通过全量验证与许可证/SBOM 检查；首轮 job 耗时 1 分 28 秒，仅有两项非阻塞工具链弃用提示（`actions/checkout@v4` 与 `actions/setup-java@v4` 的 Node.js 20 提示、`setup-java v4` 弃用提示） |

## RC2 镜像供应链证据

| 项目 | 结果 | 证据 |
|---|---|---|
| 镜像 SBOM | 247 个组件：1 个发行版标识、108 个 Ubuntu 包、1 个 Java 运行时、137 个 Maven 运行制品；246 个已声明、0 个未知、1 个不适用；重复生成逐字节一致 | [sbom.cdx.json](../compliance/rc2/sbom.cdx.json) |
| 许可证清单 | 136 个运行时 BOOT-INF/lib 条目中 135 个与 Maven SBOM 哈希一致，1 个为 Spring Boot repackage 工具 JAR；人工归一化与补充记录随清单保存 | [image-licenses.json](../compliance/rc2/image-licenses.json) |
| 新鲜漏洞扫描 | Trivy `0.76.2`，扫描时间 `2026-12-22T04:00:02Z`，漏洞库更新于 `2026-12-22T01:12:17Z`。48 项（25 个唯一 CVE）：0 CRITICAL、0 HIGH、43 MEDIUM、5 LOW，可修复 0、未修复 48，全部为 Ubuntu 24.04 基础包，门禁 `PASS` | [vulnerabilities.json](../compliance/rc2/vulnerabilities.json) |
| 证据哈希 | `sbom.cdx.json` `fd6e293c70cf30bcb8a4b46eb9f228f03fa879c6e777ac9f2c0839d59c2377ac`；`image-licenses.json` `a5e4d88b260e1229fefefe011930c08d09b46fa38403eb3316a568903fad6e20`；`vulnerabilities.json` `3901069eeda49c88802183ba654b541b6645353d2896803b14c9e0029d53c3bc` | [rc2 README](../compliance/rc2/README.md) |
| 本地摘要与签名演练 | 回环注册表 manifest digest 与本地镜像 ID 一致；Cosign v3.1.7 正向验签退出 0、错误公钥退出 1；subject.digest 与镜像摘要一致，签名 manifest `sha256:683432d5055610e29c9a4035a9d32d14e1ddc718100966a110d63ccd5db4a99b`，bundle `sha256:0783de2867501e7dbb9bf7b245aa35da79cc04b4014c4b30f95e11ad0f07f411`；`validationOnly: true`，透明日志与时间戳阈值 0 | [signature.json](evidence/rc2/signature/signature.json)、[rc2-signature.md](rc2-signature.md) |

RC1 镜像合规产物保留在 `docs/compliance/images`，未被 RC2 覆盖。残留 48 项均为当前 Ubuntu 仓库无修复版本的 `affected` 项，不能表述为镜像无已知漏洞；尚无具名安全负责人书面接受。本地 Cosign 演练使用一次性密钥并关闭透明日志与时间戳阈值，不属于正式签名；RC2 未执行正式 KMS/HSM 签名、透明日志条目或生产注册表不可变摘要发布。

## RC2 镜像隔离演练复验

在候选镜像 `ai-capability-platform:0.3.0-rc2-e69e052` 上重跑本地隔离演练，全部通过。完整记录见 [RC2 隔离演练摘要](evidence/rc2/drills.md) 与 [verification-summary.json](evidence/rc2/verification-summary.json)。

| 演练 | RC2 结果 | 证据 |
|---|---|---|
| 解析隔离 | 损坏 PDF 无写入、停机 503、健康保持、恢复后可检索 | [drills.md](evidence/rc2/drills.md) |
| 文件加固与 AppArmor | seccomp 拒绝 AF_INET；内核 AppArmor 拒绝白名单外执行；Markdown/DOCX/PDF 正常解析；zip bomb、2049 条目 DOCX、超长文本 413 无部分写入；突发 1 成功与 7 次 `PARSER_BUSY` 无槽位泄漏；停机重启 fail-closed；profile 已卸载 | [drills.md](evidence/rc2/drills.md) |
| 真实 clamd 正向与负向 | ClamAV 1.5.5、特征库 28218（年龄 78456 秒）拒绝 EICAR，停机 503 无部分写入与恢复通过；过期特征库 28210（年龄 769703 秒）干净上传 503 且零写入；扫描容器受限与指标导出通过 | [drills.md](evidence/rc2/drills.md) |
| Worker SIGTERM 排空 | 在途 Run 15.3 秒完成，退出码 143，租约持续续期，排队 Run 保持未领取，重启后仅执行一次 | [drills.md](evidence/rc2/drills.md) |
| 逻辑备份恢复 | 223913 字节归档恢复至新库，V1–V16、所有权、ACL、文件、向量与检索一致；V15 恢复库撤权 403、源库 200；V16 IDP 事件元数据、唯一索引、有效决定索引与 3 条事件约束保留 | [drills.md](evidence/rc2/drills.md) |
| 定时备份与异地移交 | 加密备份、异地上传握手、失败保留本地对象并跳过清理、成功移交后清理过期对象、解密恢复通过 | [drills.md](evidence/rc2/drills.md) |
| WAL/PITR | 基础备份 50356 KiB（0.36 秒），提升 0.69 秒，8 个 WAL 文件 114696 KiB；V1–V16 历史、V14 聚合、V15 恢复点前撤权、V16 IDP 事件元数据及索引约束、pgvector 0.8.4 与 HNSW 保留，恢复点后写入排除 | [drills.md](evidence/rc2/drills.md) |
| 持续负载与故障注入 | 60 秒、4 客户端：全部请求零错误，accept P95 22.866 ms、dispatch P95 58.947 ms，接管 40.409 ms，全部故障注入通过并清理资源 | [stability.json](evidence/rc2/stability/stability.json) |
| 分档负载 | 2/4/6 客户端各 15 秒：三档均零错误，总体 accept P95 25.412 ms、dispatch P95 89.689 ms，六条恢复时间已记录 | [stability.json](evidence/rc2/stability-staged/stability.json) |
| 告警路由 | 42 条规则通过；隔离 Alertmanager 0.27.0 将数据库连接超时路由至 critical、解析拒绝路由至 warning | [drills.md](evidence/rc2/drills.md) |
| 本地摘要与签名 | 回环注册表摘要一致，Cosign 正反向验签通过 | [rc2-signature.md](rc2-signature.md) |

集成复验发现 `dev/check-stability.py` 仍硬编码 Flyway 最高版本为 15，与合并后的 V16 冲突。已在 `d883e75` 改为按迁移目录动态校验版本并新增契约测试；演练报告标题同步去除 RC1 字样。该修复不改变应用代码与镜像摘要。

## P1 至 P8 准入矩阵

负责人栏在未提供具名人员时保留责任角色，不虚构姓名。所有代码、镜像与报告均绑定 `e69e052df24dd71ab69b1772ff5bf20c92c6031a` 和本地镜像 `sha256:a9d83141b97e8b067679079540fb5ab305979e1a6676830f2ddf7195492d1708`。本地隔离演练已完成复验，但 P1 至 P8 仍无目标环境实测报告，RC2 统一门禁工具当前只能以示例夹具自测，不能点亮生产门禁。

| 编号 | 工作项 | 负责人 | RC2 已验证范围（本地工程证据） | 风险与未验证范围 | 结论 |
|---|---|---|---|---|---|
| P1 | 身份与撤权同步 | 平台身份负责人、安全负责人待指定 | 签名 Webhook 撤权连接器、V16 事件表与唯一索引、活动/上一轮密钥、时间戳防重放、事件年龄、幂等、409 冲突、乱序审计保留、API 403、SSE 断流、Worker 阻断、恢复后旧令牌与旧任务失效。证据见 [idp-sync.md](idp-sync.md) | 真实目标 IdP 协议对接、密钥托管与轮换周期、时钟同步、真实传播时延、审批隔离与值班告警未实测 | **NO-GO**，本地模拟通过，目标 IdP 阻断 |
| P2 | 模型质量与成本 | 模型负责人、数据责任方待指定 | RC1 已交付评测、双模型比对与账单对账工具；RC2 集成未新增目标评测执行 | 经授权标注语料、数据外发许可、DeepSeek 与本地 Ollama 真实对照、引用准确率、拒答、字段依据、真实账单逐笔对账、目标限流未完成 | **NO-GO**，目标输入阻断 |
| P3 | 目标容量与长稳 | SRE、平台负责人待指定 | 四类直方图桶可配置；分档长稳驱动最多 12 档；候选镜像重跑 60 秒 4 客户端与 2/4/6 三档均零错误，accept P95 22.866/25.412 ms，六条恢复时间与故障注入通过，并修复 V16 迁移版本断言。见 [stability.md](stability.md)、[drills.md](evidence/rc2/drills.md) | 仅本地 2 CPU 合成环境。未在目标规格执行多档长稳与容量拐点测试，无目标数据库/网络故障注入、SSE 分位数与长尾数据 | **NO-GO**，本地复验通过，目标容量未验证 |
| P4 | 监控与告警路由 | SRE、值班负责人待指定 | 42 条规则通过 Prometheus 2.55.1 校验；12 条记录规则按 5 分钟窗口计算 P50/P95/P99，新增 6 条分位数告警并移除旧平均延迟告警；隔离 Alertmanager 0.27.0 实际路由 critical 与 warning 通过；目标 Prometheus 快照采集仅 HTTPS 或回环 HTTP、私有令牌、无重定向 | 目标 Prometheus/Alertmanager 接入、真实值班触发、去重、静默、升级演练与阈值校准未执行 | **NO-GO**，本地规则与隔离路由通过，目标接入阻断 |
| P5 | 灾备与备份 | 数据平台负责人、安全负责人待指定 | 候选镜像重跑逻辑恢复（223913 字节，V1–V16，V15 恢复库撤权 403，V16 IDP 事件元数据、索引与约束保留）、定时备份与异地上传握手、WAL/PITR（基础备份 50356 KiB，8 个 WAL 文件 114696 KiB，V1–V16、V15 撤权与 V16 事件元数据保留，pgvector 0.8.4 与 HNSW 恢复一致）全部通过 | 真实异地对象存储、KMS/HSM、对象锁、跨区域恢复、批准 RPO/RTO、持续 WAL 归档、恢复点后的身份决定对账与目标环境 V16 撤权保持未验收 | **NO-GO**，本地恢复复验通过，目标灾备未验证 |
| P6 | 文件安全与隔离 | 安全负责人、平台负责人待指定 | 候选镜像重跑解析隔离、seccomp 拒绝 AF_INET、内核 AppArmor 拒绝白名单外执行、压缩炸弹/条目/文本上限与槽位耗尽、真实 ClamAV 1.5.5/28218 正向与过期 28210 负向 503 零写入、Worker SIGTERM 排空 15.3 秒全部通过，profile 与临时资源已清理 | 目标内核与容器运行时组合、更多真实恶意样本、目标环境 clamd 特征库刷新与回滚调度未验收 | **NO-GO**，本地隔离复验通过，目标内核阻断 |
| P7 | 生产配置与预检 | 平台负责人、发布负责人待指定 | `dev/check-target-preflight.py` 的 `manifest` 校验 10 类目标域与连接预算并生成无密参考部署清单；`config` 镜像生产配置校验并检查秘密文件权限、占位拒绝与日志泄露，只输出绑定名与配置键。见 [target-preflight.md](target-preflight.md) | 未取得目标部署清单、秘密管理方案与完整配置，未执行目标预发布弱配置拒绝启动和秘密注入实测；模板默认 `example_template` 会被拒绝 | **NO-GO**，工具就绪，目标清单未验收 |
| P8 | 供应链与发布放行 | 发布负责人、安全负责人待指定 | 统一门禁校验 P1 至 P8 报告齐全、同一提交/OCI 摘要/JAR SHA-256/配置版本、报告哈希、UTC 时间、负责人/复核人、风险接受与签名策略；RC2 候选镜像完成 SBOM、许可证清单、新鲜扫描（0 HIGH/CRITICAL）、本地镜像绑定与回环 Cosign 正反向验签演练 | 生产注册表不可变摘要、正式 KMS/HSM 签名与透明日志策略、48 项残留漏洞书面接受、P1 至 P8 具名负责人与目标报告、明确发布授权均未完成 | **NO-GO**，候选可审计，正式发布阻断 |

## 未验证范围与阻塞

- 目标 IdP 参数、测试身份、权限与撤权事件通道未提供，P1 仅完成本地模拟验收。
- 经授权统一标注语料、数据外发许可与真实模型账单未提供，P2 未执行。
- 目标数据库、计算规格、存储、网络与负载模型未提供，P3 未执行。
- 目标 Prometheus、Alertmanager 与真实值班渠道未提供，P4 未执行。
- 真实异地对象存储、KMS/HSM、对象锁与批准 RPO/RTO 未提供，P5 未执行。
- 目标内核、容器运行时、恶意样本集与特征库刷新要求未提供，P6 未执行。
- 目标部署清单、秘密管理方案与完整配置未提供，P7 未执行。
- 生产注册表、正式签名信任根、透明日志策略、残留风险接受人与 P1 至 P8 具名负责人未提供，P8 未完成。
- 未获得明确发布授权；未合并 `main`、未创建标签、未发布生产版本。未读取或写入任何真实凭据。

## 放行条件与下一步

1. 保持 `main` 为 `7a07d78`，保持 `codex/v0.3-candidate` 与 RC1 证据不变。
2. 提供目标环境输入后，按 P1 至 P8 逐项执行目标实测，并在 [target-verification.md](target-verification.md) 与 [rc2-release-gate.md](rc2-release-gate.md) 规定的格式中生成绑定 `e69e052`（或冻结后的最终提交）与统一镜像摘要的报告，填写具名负责人、复核人、UTC 时间、原始测量分母与结论。
3. 由发布负责人确定生产注册表不可变保留、KMS/HSM 签名与透明日志或经批准离线策略；由安全负责人书面接受残留 MEDIUM/LOW 风险；由各领域指定具名负责人。
4. 冻结最终提交后重新构建不可变镜像，集中执行全量 `clean verify`、Python 契约测试、隔离与目标演练、SBOM、许可证清单、新鲜漏洞扫描与正式签名正反向验签，使全部报告绑定同一提交、JAR、OCI 摘要与配置版本。
5. 仅在 P1 至 P8 全部有效、负责人评审通过并获得明确发布授权后，才执行主线合并、正式 `v0.3.0` 标签、生产镜像推送与发布。
