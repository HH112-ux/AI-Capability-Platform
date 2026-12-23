# R3 内部试用与任务评测

**当前没有试用产品。** 下述流程已用独立测试身份和本地真实模型演练。试用记录应由实际产品团队提供，合成样本、工程人员构造的复核和模型自评均不计入内部使用。

## 决定试用范围

接入前在产品获准的存储位置登记产品、任务目标、数据来源与修订、用途、可用模型与环境、权限范围、负责人、保留与清理安排。评测集描述只写可公开给本应用管理员的来源编号与条件。输入、预期结果、模型输出和复核理由都会持久化。不要把原文、真实令牌、账单或明细报告提交到仓库。样本范围发生变化时创建新的评测集修订。

产品侧使用既有应用身份和[模型绑定](model-streaming.md)。用各自令牌读取同一 `capabilityId`、版本和 Schema，检查各自上限及部署授权。绑定修订和 `contractHash` 可能不同。普通产品请求使用 `capabilities.read`、`runs.create`、`runs.read` 等已授予权限，勿向产品客户端分发目录管理令牌。

以 `/api/v1/apps/{app}` 为根路径。

1. 产品通过 `POST /capabilities/{capabilityId}/versions/{version}/runs` 提交，指定 `mode=ASYNC` 与每个逻辑请求唯一的 `Idempotency-Key`。网络重试使用原键与原请求。保存返回的 Run ID。
2. 通过 `GET /runs/{runId}` 获取终态，或[订阅增量](model-streaming.md)。区分受理失败、执行错误、拒答和缺字段。HTTP 422 时先修正输入，变更请求后用新键提交。中断或用量未知时保留原 Run，不盲目重试。核对不同应用不能读取彼此的配置、结果和用量。
3. 用应用内有 `platform.catalog.manage` 的身份通过 `POST /admin/evaluations/datasets` 固定版本化样本。问答还需 `knowledge.read`。样本按真实任务抽样，保留失败、缺字段和无证据样本，提前标注正确值与拒答条件。以下仅为合成提取样例。

```json
{
  "datasetKey": "invoice",
  "description": "synthetic rehearsal v1",
  "cases": [{
    "input": {
      "text": "Invoice total amount: 688.",
      "fields": [
        {"name": "amount", "description": "total invoice amount", "type": "integer", "required": true},
        {"name": "code", "description": "invoice code", "type": "string", "required": false}
      ]
    },
    "expectedOutput": {"fields": {"amount": 688, "code": null}, "validation": {"valid": true, "errors": []}},
    "expectedOutcome": "PARTIAL",
    "weight": 1
  }]
}
```

4. 向 `POST /admin/evaluations/runs` 提交样本修订和产品所用绑定修订。下面的编号需要与实际快照对应。评测会再次调用模型，可能产生费用。产品 Run 与评测调用分别计数。

```json
{"datasetKey":"invoice","datasetRevision":1,"capabilityId":"structured-extraction","version":1,"bindingRevision":2,"timeoutSeconds":300}
```

5. 读取 `GET /admin/evaluations/runs/{evaluationRunId}` 和其 `/results`。知识问答的实际结果和预期引用均复核当前访问权，权限变化后可能无法再读。不要用旧导出绕过撤权。未完成样本和实际已评分样本分别列出。Worker 接管时复用已存结果，发现未完成的外部调用时保留 `pendingUsage` 并停止自动重发。

## 阅读逐样本结果

| 字段 | 解释 |
| --- | --- |
| `status`、`score`、`weightedScore`、`eligible` | 沿用精确匹配与候选门禁，运行成功只表示评测已执行 |
| `assessment.formatStatus` | 结构有效、无效或未评测。字段缺失时可有合法的部分结果 |
| `assessment.qualityPassed`、`counts`、`failures` | 独立任务判定、各维度分子分母和失败分类。缺少质量判定的样本不算通过 |
| `review` | 单独记录复核结论和理由。未复核的结果不代表用户接受 |
| `durationMillis`、`usage` | 逐样本执行时间和回执。产品 Run 用创建到完成时间计算端到端时延 |

评分器通过 `TaskScorer` 按已发布执行器及其版本注册，重复注册启动失败，未注册执行器保留精确匹配。V21 新列均可空，旧记录不会根据当前部署反推历史模型。

- **提取** 按输入字段统计正确值、应为空、遗漏、多报、错值。未标注或为 null 的预期值视为应为空。返回值的依据使用原文 UTF-16 起止偏移核对，区间左闭右开。原文出现相同数字并不能证明业务含义正确，仍需检查字段值。通过结构校验但缺少原文支持时标记 `UNSUPPORTED_EVIDENCE`。
- **抽取式问答** 对照标注来源、完整引用、摘录与回答。记录应拒答与实际拒答。缺证样本的预期输出为 `{"outcome":"INSUFFICIENT_EVIDENCE","citations":[]}`，同时设置同名 `expectedOutcome`。重新索引或修订文档后先核对标注版本。
- **生成** 可在单个 case 中加入 `"qualityRules":{"requiredTerms":["退款"],"forbiddenTerms":["保证到账"],"maxCharacters":120}`。词项按字面区分大小写，长度按 Unicode 码点计算。没有规则时仅对照预期文本。真实使用者还需复核事实、任务完成度与可用性。规则通过率、复核覆盖和接受率分别给出分母。

有目录管理权限的复核人可对已完成且有输出的样本提交一次 `POST /admin/evaluations/runs/{evaluationRunId}/results/{caseId}/review`。主体由认证上下文确定。理由应简短且不含敏感原文。成功返回 204，重复提交返回 409。复核不会改写自动得分和发布门禁。

```json
{"verdict":"REJECT","reason":"缺少产品要求的处理期限"}
```

## 统计与核对

`dev/trial_report.py` 仅读取已有记录。令牌文件权限为 0600 或 0400，读取他人的产品 Run 需要本应用 `runs.read.all` 权限。每次只统计同一应用、能力版本和绑定快照。重复使用 `--run` 加入产品 Run。来源标签由操作者声明，工具不判定内部试用是否成立。

```sh
python3 dev/trial_report.py --base-url "$BASE_URL" --app "$APP" \
  --token-file "$TOKEN_FILE" --evaluation "$EVALUATION_ID" --run "$RUN_ID" --source synthetic
```

`usage.calls` 按提交顺序保留部署、提供方和配置的模型版本名称。使用可变模型别名时无法据此确定供应商底层权重版本。确认 token 数不等于确认账单。按费率计算标为 ESTIMATED，未定价或待核对标为 UNKNOWN，无模型调用的评测为 NOT_APPLICABLE。重试后的总用量可能仍是估算。若 Run 停止时用量未知，另读 `usage.stoppedBy` 了解停止原因，迟到回执结算后仍保留该字段。

可用 `--billing` 传入[现有账单格式](production-readiness/model-quality.md)。报告只对唯一请求 ID、同币种、单次调用列出 BILLED 金额和与估算的差异。未匹配账单单列，不回写生产账本。报告省略原文、复核理由、令牌及供应商请求 ID，仍含 Run ID 与模型信息，应按试用范围保存。

## 复验和后续决策

`./mvnw -B -ntp -Dtest=TrialApiIT test` 需要 JDK 25、Python 3.11 以上、Docker 和本地 Ollama 的 `qwen3.5:9b-mlx`。测试使用临时 JWT 发行方、隔离数据库、两个应用和合成票据，通过公开 API 覆盖无效输入、授权、绑定、提交、读取、评测和报告。不会接入真实内部产品。

内部试用时按影响任务数、覆盖人数、是否阻断、是否有替代方案整理重复问题。优先核对权限越界、错误结果和任务无法完成。分别列出能力缺陷、契约不便、调度或性能问题、运维待办，保留来源、分母和复现条件。将经用户确认的产品问题提交给 R4，未获反馈的新增能力与运维改进留在后续。
