# W04 多步骤 AI Agent

在 W02 的具名审批和工具授权基础上新增离线目标决策、逐步执行与审计接口，增量迁移暂用 V24。
为防止自主选择越权、重复恢复或失控消耗，每步复核授权并强制执行时间、步数和用量预算。
保留原 V22 和现有流程，集成时先合入 W03 V23 再应用 V24，隔离验收允许从 V22 直接升至 V24，禁止将该测试库用于集成。

## 权限和可执行边界

使用带签发和过期时间的 JWT。应用路径必须与令牌中的应用一致。提交人需要 `agents.run tools.read tools.execute`，有 `tools.propose` 才可请求审批。仅本人凭 `agents.run tools.read` 查看任务，凭 `agents.run` 中止。审批人需要 `tools.read tools.review` 且须是独立具名主体。角色上限取自提交时的 JWT，不保存凭据。即时撤权依赖平台主体禁用事件、应用状态、工具停用或本地授权表，外部 IdP 仅改变下一张令牌的 scope 不会主动通知旧任务。

管理员按租户、应用、具体工具 UUID、提交人在 `platform_agent_grants` 单独授权，运行角色不能维护授权。V22 工作流授权不会自动转成 Agent 授权。撤权置 `enabled=false`，保留记录防止调用方绕开流程直接调用该工具。数据库与固定代码清单取交集，三种工具均固定为 v1，输入输出为带 `text` 的对象，建模样例在 [seed](../dev/w04.py)。

| 工具 | 类型和本地端点 | 选择依据 |
| --- | --- | --- |
| agent-normalize | READ_ONLY，stub://uppercase | 大写目标且最近观测仍含小写 |
| agent-check | READ_ONLY，stub://echo | 核对目标，或无明确转换时做保守核对 |
| agent-review | PROPOSAL，stub://echo | 目标要求审批，固定 local-draft，最终只返回批准的本地草稿 |

审核目标与审核人必须都非空，读工具这两项都留空。每个任务最多一份终稿提案。决策器为确定性离线模型桩，支持大写、核对、审批以及 uppercase、check、review 的组合。直接写入意图作为越权候选处理。下一步取决于目标、当前观测和可用工具，不接收调用方指定的步骤表、端点或审批人。即使决策桩返回列表外动作也会在派发前拒绝。

## 接口

在 `/api/v1/apps/{applicationId}` 下 POST `/agents/runs`，携带 `Idempotency-Key` 和以下 JSON，返回 202。相同主体同键同体返回原任务，不同体返回 409。GET `/agents/runs/{agentRunId}` 获取运行与审计，DELETE 同路径中止，重复取消保留原终态。

```json
{
  "goal": "大写并核对后审批",
  "text": "order-a123",
  "maxSteps": 4,
  "timeoutSeconds": 20,
  "maxTokens": 500,
  "maxSimulatedMicrounits": 1000,
  "approvalSeconds": 10
}
```

所有限额为必填正整数。步数最多 12，总时限和审批时限各至多 600 秒，模拟 Token 至多 50000，模拟微单位至多 100000。每次工具调用或提交提案计一步。离线桩在派发前按 8 加目标与本次输入的 Unicode 码点数计算模拟 Token，每个模拟 Token 占用两个模拟微单位。完成判断、等待和复核回执不计费。累计等于上限允许，下一次预计超限即停止。没有供应商价格或真实账单，`costStatus=UNKNOWN`，模拟数值不能用于结算。

- `RUNNING` 每次调度一个动作。锁定运行行并跳过其他 Worker 正在处理的行。加载当前有效授权时锁住工具和授权，复核已用工具、应用及主体状态。调用只读桩、回执、用量、断点和审计同事务提交。撤权、取消与已开始的本地动作以事务为界，不能撤销先前已提交的动作。
- `WAITING_APPROVAL` 时沿用 [W02](w02-contract.md) 的 GET `/tools/proposals/{proposalId}` 和 POST `/tools/proposals/{proposalId}/decisions`，提案中带 `agentRunId`。决定仅含 `decision` 和原 `requestHash`。相同决定重放返回原回执，摘要错误、冲突、关闭或过期拒绝。提案 TTL、原令牌过期与总截止时间取最早者。审批等待计入总时间。审核通过后由 Worker 重新核对身份、具名授权与在用工具，单次恢复到 `SUCCEEDED`，不触发外部执行。
- `STOPPED` 在 `state.reason` 记录 STEP_LIMIT、TIME_LIMIT、TOKEN_LIMIT、COST_LIMIT、TOOL_DENIED、ACCESS_REVOKED、PROPOSAL_REJECTED、PROPOSAL_EXPIRED 或工具失败原因。`CANCELLED` 记录 MANUAL_CANCEL。超时由轮询落库，超时后的决定与新派发受独立检查。终态不再调度。
- 运行返回 `request`、`state`、`audit`、创建、更新和截止时间。仅成功返回 `state.output`。审计按 ID 排序，工具动作含候选清单、目标意图、选择依据、版本、输入输出长度与摘要或提案标识、微秒耗时、模拟用量与费用状态。用 `invocationId` 查只读回执，用 `proposalId` 关联 W02 决定、具名主体、摘要和审计。决策依据为简短业务说明。只使用合成文本，任务请求、最近观测和回执在数据库保留原文。
