# RC2 统一证据门禁、残留风险与正式签名策略

> 适用范围说明：本项目是开源通用 AI 能力平台。本页门禁工具适用于部署方需要正式生产准入、或维护者需要对某个具体发布制品执行完整生产级门禁的场景；开源平台候选发布的平台侧条件与部署方自验责任划分见 [RC2 开源发布候选与部署自验说明](rc2-candidate.md)。

`dev/check-rc2-release-gate.py` 提供三个失败关闭的检查入口：`gate` 汇总并核对 P1 至 P8 证据与供应链产物，`risks` 校验残留漏洞的书面风险接受，`signing` 校验正式 KMS/HSM 签名与正反向验签策略。所有输出固定声明 `productionReleaseAuthorized: false`，不授予发布权，不合并 `main`，不创建标签，不推送生产注册表。

## 统一证据门禁

```bash
python3 -B dev/check-rc2-release-gate.py gate \
  --bundle "$RC2_BUNDLE" \
  --output-dir "$NEW_GATE_DIRECTORY"
```

输出目录必须不存在。成功时写入 `rc2-gate-report.json` 与 `rc2-gate-report.md`，状态为 `RC2_EVIDENCE_GATE_PASSED`；任一阻断项存在时为 `RC2_EVIDENCE_GATE_BLOCKED` 并以退出码 2 结束。模板位于 `dev/fixtures/rc2-evidence-bundle.example.json`，分类为 `example_template`、`cleanSource: false` 且所有哈希为零值，直接执行会被拒绝；目标候选必须复制模板并替换为实际证据路径、哈希与候选绑定。

### 候选绑定

`candidate` 必须同时提供：

- `revision`：40 位小写十六进制干净提交。
- `imageId`：`sha256:` 前缀的 64 位 OCI 摘要。
- `jarSha256`：64 位小写十六进制 JAR 哈希。
- `configVersion`：非空安全标签。
- `cleanSource: true`。

`bundle.classification` 必须为 `rc2_target_candidate`，`evaluatedAt` 为 UTC 时间。包或任一报告声明 `productionReleaseAuthorized: true` 直接阻断。`releaseAuthorization` 即使记录为已授权且字段完整，也只作为观察值展示，门禁本身仍不授权任何合并、标签或发布动作。

### P1 至 P8 报告

`reports` 必须恰好覆盖 `P1` 至 `P8`，每项包含相对路径 `path` 与文件 `sha256`。路径不得为绝对路径，解析后不得跳出证据包目录，文件必须是常规非符号链接 JSON 且不超过 5 MiB；文件内出现 PEM 私钥标记直接阻断。报告 SHA-256 与声明不一致时失败关闭。

每份阶段报告必须满足：

- `schemaVersion: 1`、`phase` 与包条目一致、`classification: target_environment`。
- `revision`、`imageId`、`jarSha256`、`configVersion` 与统一候选及全部其他阶段完全一致；任何跨报告冲突单独报告。
- `startedAt`、`finishedAt` 为 UTC 且结束不早于开始；`owner` 与 `reviewer` 为具名安全字符串且互不相同；`conclusion` 只能为 `GO` 或 `PASS`。
- `checks` 非空且每项 `passed: true`；检查项名称唯一，若声明 `evidenceSha256` 必须为 64 位小写十六进制。
- `risks` 中严重级别为 `CRITICAL` 或 `HIGH` 的风险必须 `status: closed` 且提供 `closureReference`；`MEDIUM`/`LOW` 可为已关闭或 `accepted`，接受项必须提供 `acceptanceReference`，并在风险接受文件中存在同引用的书面批准，否则阻断。

### 供应链产物

`supplyChain` 中每个引用同样核对相对路径、目录边界、文件哈希与声明的 SHA-256：

| 引用 | 必填绑定与拒绝条件 |
|---|---|
| `sbom` | 引用文件哈希匹配；`generatedAt` 为 UTC；`components > 0`；`unknownLicenses == 0`；`reviewItems == 0`；候选绑定字段与统一候选一致 |
| `licenseInventory` | 引用文件哈希匹配；`checked: true`；`reviewItems == 0`；`generatedAt` 为 UTC；候选绑定字段一致 |
| `vulnerabilities` | 引用文件哈希匹配并交给残留风险检查；扫描报告必须绑定统一候选且满足新鲜度与计数一致性 |
| `riskPolicy` / `riskAcceptance` | 引用文件哈希匹配并交给残留风险检查 |
| `signingPolicy` / `signature` | 引用文件哈希匹配并交给正式签名检查 |

## 残留漏洞风险接受

```bash
python3 -B dev/check-rc2-release-gate.py risks \
  --scan "$VULNERABILITY_REPORT" \
  --policy dev/fixtures/risk-policy.example.json \
  --acceptance "$WRITTEN_RISK_ACCEPTANCE" \
  --candidate "$CANDIDATE_JSON" \
  --evaluated-at "$UTC_TIMESTAMP" \
  --output-dir "$NEW_RISK_DIRECTORY"
```

`risks` 输出 `risk-report.json` 与 `risk-report.md`，状态为 `RESIDUAL_RISK_ACCEPTED` 或 `RESIDUAL_RISK_BLOCKED`。`gate` 复用同一校验逻辑，并把报告中引用的风险接受编号与已接受批准交叉核对，引用未知批准同样阻断。

策略与扫描要求：

- 风险策略必须 `classification: target_production`，阻断级别必须包含 `CRITICAL` 与 `HIGH`，允许接受级别只能是 `MEDIUM`/`LOW` 且不得与阻断级别重叠；必须要求书面接受与补偿控制；最大接受期限 1 至 365 天；扫描数据库年龄上限 1 至 168 小时；扫描年龄上限 1 至 720 小时；批准人必须同时包含 `owner` 与 `reviewer`。
- 扫描报告必须为生产分类、绑定统一候选、`gate: PASS`、工具有版本、数据库更新时间与扫描时间为合法 UTC 且数据库不早于上限、扫描不早于评估时间且不过期；`summary` 中 `critical`、`high`、`medium`、`low`、`unknown` 必须为与 `findings` 逐项统计一致，`critical` 与 `high` 必须为 0。
- 任一 `CRITICAL`/`HIGH` 发现直接阻断；未知严重级别阻断；每个 `MEDIUM`/`LOW` 发现必须被一条书面批准覆盖，未覆盖发现阻断。
- 每条批准必须匹配实际发现的标识、包名与严重级别；未知发现或重复批准阻断；负责人与复核人具名且不同；理由至少 10 个字符；补偿控制非空；批准引用必填；接受时间不得晚于评估时间；到期时间必须晚于评估时间且接受窗口不超过策略上限；`scope` 必须同时包含候选镜像摘要与提交。
- 接受文件必须绑定同一候选、`evaluatedAt` 与评估时间一致（24 小时内）、`scanSha256` 精确等于实际扫描文件 SHA-256。

## 正式签名与验签策略

```bash
python3 -B dev/check-rc2-release-gate.py signing \
  --evidence "$FORMAL_SIGNATURE_EVIDENCE" \
  --policy dev/fixtures/signing-policy.example.json \
  --candidate "$CANDIDATE_JSON" \
  --evaluated-at "$UTC_TIMESTAMP" \
  --output-dir "$NEW_SIGNING_DIRECTORY"
```

`signing` 输出 `signing-report.json` 与 `signing-report.md`，状态为 `FORMAL_SIGNING_VERIFIED` 或 `FORMAL_SIGNING_BLOCKED`。模板 `dev/fixtures/signing-policy.example.json` 与 `signing-evidence.example.json` 展示字段结构，证据模板分类为 `example_template`，不是正式签名。

策略必须为生产分类并满足：允许注册表列表非空；传输只允许 `https`；禁止回环注册表；要求不可变摘要引用、硬件密钥、透明度、负向验签与载荷摘要匹配；允许的密钥提供方只能是无硬件令牌的软件密钥以外的 `pkcs11-hsm`、`cloud-kms-hsm`、`aws-kms`、`gcp-kms`、`azure-kcvp` 等硬件或托管 KMS；允许算法限于 `ECDSA_P256_SHA256`、`RSA_PSS_SHA256`、`ED25519`；透明模式限于 `rekor` 或 `approved_offline`；最大签名年龄 1 至 720 小时；至少 2 名批准人与明确的必需角色。

证据必须满足：

- `classification: target_production`，候选绑定字段与统一候选一致；`signatureReference` 必须为 `<registry>/<repository>@sha256:<digest>` 形式，不带标签且摘要等于候选镜像摘要；注册表主机在允许列表内、非回环、传输为 HTTPS、`immutableDigest: true`。
- `signedAt`、`verifiedAt` 为合法 UTC，`verifiedAt >= signedAt`，评估时签名年龄不超过策略上限。
- 签名者提供方在允许列表内、`hardwareBacked: true`、算法在允许列表内，并声明密钥引用与密钥标识。
- 透明度模式为 `rekor` 时要求非回环 HTTPS 日志地址、条目标识及签发至验签之间的日志包含时间；`approved_offline` 要求批准引用、批准人与批准时间，且批准时间不晚于验签时间。
- 载荷媒体类型为 OCI manifest/index 或 Docker v2 manifest，载荷摘要等于候选镜像摘要。
- 正向验签退出码为 0、验证摘要等于候选镜像摘要、验证器与策略引用必填、验签时间位于签名之后且不晚于评估时间。
- 负向验签必须声明预期失败且退出码非 0、失败原因非空、错误密钥标识不同于签名密钥标识、时间不晚于评估时间；缺少负向验签、用同一密钥反测或反测实际通过均阻断。
- 批准人至少达到策略要求人数、姓名唯一且不重复、批准角色覆盖全部必需角色、时间不晚于评估时间。

## 验证与边界

分支 `codex/v0.3-rc2-release-gate` 上 Python 契约测试共 46 项通过，其中新增门禁专项 26 项，覆盖统一候选冲突、缺失/重复阶段、报告与证据哈希、阶段结论与检查、未关闭高风险、风险接受引用交叉核对、路径逃逸、SBOM/许可证/扫描/签名引用、残留风险策略与接受窗口、扫描新鲜度与计数、硬件签名、正反向验签、透明度策略与批准角色。示例夹具均显式标记为模板或位于 `example_template` 分类，直接运行会失败关闭。

未验证范围：本工具面向部署方目标环境生产准入，仓库未提供真实目标环境的 P1 至 P8 报告、目标扫描、正式 KMS/HSM 签名、透明日志条目与具名负责人结论；工具验证的是证据结构与一致性门禁，不能替代真实目标实测与生产注册表发布。部署方未完成自身目标环境证据时，其生产发布结论保持 **NO-GO**；这不影响开源平台 `v0.3.0` 源码与 GitHub Release 已发布。
