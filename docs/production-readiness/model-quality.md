# 模型质量、成本与可靠性准入证据

本页对应 v0.3 生产准入 P2。当前分支补齐了可重复的模型调用治理和评测基线，但**尚未完成目标环境验收**：仓库没有目标标注语料，也没有目标 DeepSeek 账单或目标 Ollama 主机上的容量、长稳测量。自动生成的报告不能替代发布评审，也不能授权正式发布。

## 结论与边界

| 项目 | 当前结论 | 可核对证据 |
|---|---|---|
| 模型调用失败保护 | 已实现并有专项自动化测试 | 有界重试、退避、`Retry-After`、整体截止时间、并发槽、显式同供应商 fallback |
| 成本与用量口径 | 已实现并有专项自动化测试 | 按模型输入/输出费率、未知价格与免费价格区分、估算标记、运行 `usage` 扩展字段 |
| 低基数可观测性 | 已实现并有标签白名单测试 | `platform.model.*` 调用、耗时、token、费用、重试、fallback 与并发指标 |
| 可重复评测工具 | 已实现并有合成夹具契约测试 | `dev/check-model-readiness.py` 输出 JSON 与 Markdown |
| DeepSeek 与本地 Ollama 目标质量对照 | **待目标环境验收** | 需要同一份具备来源和人工复核记录的标注语料，以及明确的数据外发许可 |
| 供应商账单逐笔对账 | **待目标环境验收** | 需要用供应商账单导出按 `providerRequestId` 对账；仓库内没有真实账单 |
| 生产速率限制与容量 | **待目标环境验收** | 需要目标配额的限流、突发、长稳和降级演练 |

v0.2 模型联调曾用合成输入完成 DeepSeek V4 Flash 与本地 Qwen 的生成、提取调用并取得 token 用量，但费用未核对，也没有目标标注语料。该记录只证明协议互通，不满足本阶段的模型质量和成本门槛。

## 调用可靠性

模型适配器关闭 SDK 或 HTTP 客户端内部重试，统一由平台执行有界策略。策略只作用于生成、提取、评测和本地引用选择中的模型请求，不重试工具调用、审批、工作流子任务或其他可能产生副作用的动作。

| 配置 | 默认 | 约束与语义 |
|---|---:|---|
| `platform.model.retry-attempts` | `2` | 范围 `0–3`，表示首次请求之外的额外重试次数；主模型最多 `1+retryAttempts` 次，随后最多一次 fallback |
| `platform.model.retry-backoff` | `250ms` | `1ms–10s`，指数退避起点 |
| `platform.model.maximum-retry-backoff` | `5s` | 不小于基础退避且不超过 `30s`；指数退避在此封顶，但服务端 `Retry-After` 更长时不会提前重试 |
| `platform.model.fallback-model` | 空 | 可选，必须已发布在该模式的 `allowedModels` 中；只能指向同一供应商端点。Ollama 禁止 `:cloud` 或 `-cloud` 模型，离线桩不允许 fallback |
| `platform.model.maximum-concurrent-requests` | `32` | 每次上游请求单独占用一个并发槽；退避等待时释放槽位，下一次尝试重新申请 |

重试规则如下：

- `408`、`425`、`429`、`5xx`、连接 I/O 与超时属于可重试失败。
- `400`、`401`、`403`、`404`、`409`、`422` 等永久客户端错误、中断和无效响应不重试，也不会切换到 fallback。
- `Retry-After` 支持秒数和 RFC 1123 HTTP 日期。等待时间取指数退避与服务端要求中的较大值，并且必须严格小于剩余截止时间；放不进剩余预算时立即失败。
- 整体截止时间覆盖并发槽等待、每次上游调用和退避。若首次调用前已到期，不会标记供应商尝试已提交。
- 一个逻辑 Run Attempt 跨内部重试只记录一次 `SUBMITTED`，避免一次逻辑尝试被写入多条尝试记录。若所有上游调用失败，原有“外部结果可能未知”保护仍然生效。

`Completion` 与 `ai_runs.usage_json` 新增以下可审计字段：

- `requestedModel`：绑定最初请求的模型。
- `model`：实际返回结果的模型；发生 fallback 时与请求模型不同。
- `providerAttempts`、`failedProviderAttempts`：实际发出的上游请求数与失败数。
- `fallbackUsed`、`degraded`：是否进入显式 fallback，以及本次结果是否为降级结果。
- `failureCodes`：按发生顺序记录的安全错误码，如 `MODEL_HTTP_429`、`MODEL_HTTP_503`，不包含响应正文或提示词。
- `pricingConfigured`：本次实际尝试的模型是否都有明确费率。只要任一尝试模型缺少价格，就为 `false`。
- `estimated`：缺少 token 用量、存在失败上游尝试、发生 fallback 或价格未配置时为 `true`。此时 `costMicrounits` 是当前成功的可计算部分，不能当作最终账单金额。
- `providerRequestId`：成功响应的供应商请求标识，用于与账单对账；该值不进入指标标签或评测报告。

## 按模型计费

费率单位是“每百万 token 的货币 microunits”。`platform.billing.model-rates` 使用分号分隔、等号连接模型与费率，斜杠分隔输入和输出费率：

```text
deepseek-chat=140000/280000;qwen3.5:9b-mlx=0/0
```

上述示例表示每百万输入、输出 token 分别采用斜杠两侧的 microunits 费率。模型名可以包含冒号。显式 `0/0` 表示已确认免费，`pricingConfigured=true`；没有命中的模型回退到全局输入/输出费率，若全局费率也都是 `0`，则 `pricingConfigured=false`、`estimated=true`，平台不会把未知价格显示为已确认成本。

对应环境变量为 `PLATFORM_BILLING_MODEL_RATES`。配置格式错误、负费率、重复模型或缺少一侧费率时拒绝启动或首次绑定配置，不能静默按零费处理。生产云端允许列表的每个模型均需正输入及输出费率。按每个绑定模型的最大请求次数和不同备用模型的一次请求计价，取两条路径中较高的预算预留，同时保留原有下限。

## 低基数指标

Prometheus 端点增加以下 Micrometer 指标：

| 指标 | 类型 | 标签 | 用途 |
|---|---|---|---|
| `platform_model_attempts_total` | Counter | `provider`、`model`、`attempt_type`、`result`、`failure_category` | 每次上游请求的结果 |
| `platform_model_latency_seconds` | Timer | 同上 | 单次上游调用耗时 |
| `platform_model_completions_total` | Counter | `provider`、`requested_model`、`model`、`outcome`、`fallback_used`、`degraded` | 逻辑完成结果与降级率 |
| `platform_model_retries_total` | Counter | `provider`、`reason`、`retry_after` | 退避重试次数与原因 |
| `platform_model_fallbacks_total` | Counter | `provider` | 进入 fallback 的次数 |
| `platform_model_tokens_total` | Counter | `provider`、`model`、`direction`、`estimated` | 输入/输出 token |
| `platform_model_cost_microunits_total` | Counter | `provider`、`model`、`pricing_configured`、`estimated` | 平台估算或确认的费用 |
| `platform_model_capacity_rejections_total` | Counter | `provider` | 并发槽在期限内不可得的拒绝 |
| `platform_model_concurrency_available` | Gauge | 无 | 当前可用模型并发槽 |

标签不包含租户、应用、用户、Run ID、供应商请求 ID、提示词、文档或响应内容。评测 Worker 和本地引用选择共用同一执行器与并发槽。评测表当前没有 token/费用列，因此成本评测应通过 Run API 执行样本并读取其 `usage`；评测 Worker 的调用只提供质量、延迟和模型指标。

## 可重复评测工具

`dev/check-model-readiness.py` 只依赖 Python 标准库，支持 JSON 与首行 metadata 的 JSONL 语料。报告写入 `model-readiness.json` 和 `model-readiness.md`，记录语料 SHA-256、样本数、代码提交、目标标签、分母、延迟分位数和未验证边界；不会写入查询、提示词、文档、回答原文、报价摘录、供应商请求 ID 或令牌。

### 语料格式

```json
{
  "schemaVersion": 1,
  "name": "target-corpus-v1",
  "version": "1",
  "classification": "target",
  "provenance": {"source": "approved-labelled-export", "owner": "quality-owner"},
  "topK": 10,
  "spaceKey": "target-space",
  "thresholds": [
    {"metric": "retrieval.hybrid.recallAtK", "gte": 0.80},
    {"metric": "answers.successRate", "gte": 0.90},
    {"metric": "answers.citationPrecision", "gte": 0.95},
    {"metric": "capabilities.successRate", "gte": 0.90},
    {"metric": "capabilities.evidenceCompleteness", "gte": 1.0}
  ],
  "retrieval": [
    {"query": "受控查询", "expectedSourceKeys": ["source-a"]}
  ],
  "answers": [
    {"question": "受控问题", "expectedSourceKeys": ["source-a"], "shouldAnswer": true,
     "expectedQuoteContains": ["标注摘录片段"]}
  ],
  "capabilities": [
    {"capabilityId": "structured-extraction", "version": 1,
     "input": {"text": "受控输入", "fields": [{"name": "amount", "description": "金额",
       "type": "number", "required": true}]},
     "expectedOutcome": "COMPLETE",
     "expectedFields": [{"name": "amount", "equals": 125, "evidenceRequired": true}]}
  ]
}
```

分类只允许 `smoke`、`synthetic`、`target`。`target` 必须声明包含非空 `source` 与 `owner` 的 `provenance` 对象和门槛；只有 `target` 且工作树处于干净 Git 提交、无执行错误、门槛全部通过、检索与问答索引未变化、能力用量字段有效且账单全部完成对账时，状态才可能是 `AUTOMATED_TARGET_GATE_PASSED`。报告始终设置 `productionReleaseAuthorized=false`，后续仍需负责人进行生产放行评审。

检索样本每批最多 20 条调用对照接口，脚本聚合词项与混合两路的 Recall@K、MRR@K、命中率、空结果率和 P50/P95/P99。问答样本检查结果状态、引用来源覆盖与精确率、合法 UUID 标识、UTF-16 偏移/摘录长度一致性、标注摘录命中与引用索引代次稳定性。能力样本通过 Run API 执行，检查结果、结构化字段值和依据区间，并按 `usage` 聚合 token、价格配置、估算、重试、fallback 与延迟；缺失、类型错误或含非白名单错误码的用量会使评测计入错误并阻断目标门槛。只对 `FOUND` 的依据验证原文 UTF-16 切片。

供应商账单可作为可选 JSON 输入：

```json
{
  "currency": "USD",
  "entries": [
    {"providerRequestId": "from-invoice", "costMicrounits": 1234, "currency": "USD"}
  ]
}
```

对账要求账单文件声明三字母币种，每个已执行 Run 的用量均可审计，全部模型费率已配置、没有估算用量、币种一致且金额差异为零。云端模型要求每个已执行 Run 都有唯一供应商请求标识并与账单一一对应；缺失、多出、重复请求或金额不一致都会阻断目标门槛。本地 Ollama 通常不返回供应商请求标识，只有该 Run 的 `pricingConfigured=true`、`estimated=false`、`costMicrounits=0` 时，才允许不匹配供应商请求标识；此时提供与平台相同币种的空 `entries` 账单声明即可完成零费用对账。

### 运行方式

1. 在目标环境检出最终候选提交，确认 Git 工作树干净。完成目标模型和嵌入模型配置，创建独立应用绑定与知识空间，导入经批准的目标语料。凭据通过部署密钥注入；不要写入语料、命令行参数、代码或文档。JWT 模式只把令牌放在权限受限的临时文件，并通过 `--token-file` 读取；报告目录应位于工作树之外，避免生成物污染提交状态。
2. 在报告中显式记录环境、模型和向量标签，便于区分 DeepSeek 与本地 Ollama。
3. 对云端模型先确认数据外发许可。未获批的目标文档不得发送给 DeepSeek；本地 Ollama 可用于受控语料。
4. 导出供应商账单或按已批准的转换流程生成上述对账文件，并运行：

```bash
python3 dev/check-model-readiness.py \
  --base-url http://127.0.0.1:8080 \
  --application product-a \
  --space target-space \
  --corpus /secure/evaluation/target-corpus.json \
  --token-file /run/secrets/readiness-token \
  --provider-billing /secure/evaluation/provider-billing.json \
  --environment-label staging \
  --provider deepseek --model-label deepseek-target \
  --embedding-label embeddinggemma-2-740m \
  --output-dir /secure/evaluation/report \
  --require-target-gate
```

退出码 `0` 表示脚本完成且 `--require-target-gate` 未失败，`1` 表示健康检查或样本执行有错，`2` 表示目标门槛阻断。未指定 `--require-target-gate` 时仍可生成基线报告，但报告会如实标明状态。合成冒烟语料位于 `dev/fixtures/model-readiness-smoke.json`，契约测试为：

```bash
python3 -m unittest -v dev/test_check_model_readiness.py
```

## 目标环境验收清单

DeepSeek 与本地 Ollama 必须使用同一份语料、相同 `topK`、相同知识空间权限规则和相同评价分母，分别运行并保留报告。建议同时比较：

1. 词项与混合检索的 Recall@K、MRR@K、空结果率、P95，以及索引与向量模型是否稳定。
2. 带引用问答的成功率、引用覆盖、引用精确率、拒答正确率、摘录完整率和 P95。
3. 结构化提取的字段准确率、必填字段依据完整率、依据坐标有效率和任务成功率。
4. 输入/输出 token、按模型费率计算的费用、估算占比、重试/失败尝试、fallback 次数和降级率。
5. 配置的目标速率限制、限额触发、`Retry-After`、超时、降级与恢复；长稳测试另行记录目标机器规格、并发、时长和分位数。

目标环境验收报告必须与最终候选提交或镜像摘要、模型名、语料 SHA-256、账单文件和评审人绑定。当前仓库只提供工具、代码和自动化回归证据；目标语料、目标账单、真实 IdP 权限边界、数据外发审批和目标容量记录仍需在目标环境补齐。
