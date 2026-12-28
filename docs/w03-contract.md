# W03 条件与并行

V23 增量扩展工作流定义与运行，保存可选拓扑、预算和节点检查点。
并发子任务需要在一次事务内登记多个派发与分支结果，单个 current_run_id 无法满足恢复要求。
旧定义默认沿用顺序调度，保留 V22、租户隔离与原子任务账本，升级前需停止旧 Worker。

## 接口和权限

沿用 [W02](w02-contract.md) 的 API 前缀、请求头、合成身份与权限。发布用 `POST /admin/workflows`，完整请求见 [graph.json](../dev/f01/graph.json)。注册和版本读取返回 graph，未配置时沿用 W02。运行用 `POST /workflows/document-flow/versions/{version}/runs`，每次逻辑执行生成一个 Idempotency-Key。

```json
{"input":{"kind":"scan","text":"keyword: Platform"}}
```

`GET /workflows/runs/{id}` 查询，`DELETE` 取消。相同主体、应用、定义版本、幂等键及输入返回同一运行，输入变化返回 409。子任务和审计路径分别追加 `/children` 和 `/audit`。沿用应用与提交者过滤、固定绑定修订、执行前主体复查和子 Run 准入。代理只增加 document-flow 版本读取和运行路由，令牌仍从服务端临时文件读取。图内拒绝 approval 与 readTool，已有顺序流程继续使用具名审批、提案与获授权的本地只读检查。没有增加工具授权或业务写入入口。

## 编排

```json
{
  "budgetLimit": 1000000000,
  "stages": [
    {"key":"route","branches":["ocr","parse"],"field":"kind","match":"scan"},
    {"key":"content","branches":["analysis"]},
    {"key":"join","branches":["summary","keywords"]}
  ]
}
```

- 使用分阶段 DAG，最多 16 个能力步骤。每阶段有一个入口和一个等待全部选中分支的汇合点。阶段键和步骤键全局唯一，按顺序展开 branches 必须与 steps 一一对应，每分支包含一个能力步骤。不存在跳回早期阶段的边。
- 条件阶段必须有两条分支，field 指向输入 schema 的必填顶层字符串，按大小写精确比较 match，匹配取第一条，其余取第二条。未选中步骤标记 SKIPPED，不产生调用和预留。两个输出 schema 须相同，后续只通过阶段别名取值，如 `steps.route.text`。无脚本或表达式求值。
- 无条件单分支是普通步骤。无条件多分支同时入队，实际同时运行的数量受 Worker 槽位和准入限制。可用前序非条件步骤或前序阶段作为映射源，禁止引用同级、后继和可能跳过的步骤。多路汇合按步骤键返回对象，如 `steps.join.keywords.fields.keyword`。最后阶段输出经过 outputSchema 校验，声明 steps 属性时沿用完整结果包装。
- W03 运行中 currentStep 是从零开始的阶段索引，成功时等于阶段数。currentRunId 不用于图。nodeStates 按阶段键或步骤键保存 status、可选 runId、reservation。RUNNING 表示阶段已开启或子任务已派发，精确子任务状态见 children。stepResults 保存成功步骤与已汇合阶段的结果。按阶段汇合后才能启动下一阶段。
- 前端支持文档模板内连线、断开、条件顺序调整和并行汇合校验。条件节点第一条出线匹配 scan，第二条匹配 text。示例文档来自合成输入，OCR、解析、分析及摘要均用 text-generation 离线回显，关键词用 structured-extraction 桩。没有上传真实二进制文件或识别图像。

## 一致性与失败

V23 仅在 platform_workflows 增加可空 graph，在 platform_workflow_runs 增加默认空对象 node_states。沿用父表 RLS 与现有账本。工作流租约、epoch、时限与父行锁共同保护推进。每次新派发在同一事务写入整个批次、子 Run 预算预留、步骤和阶段事件、审计、状态与结果。检查点写入或释放租约失败则回滚。在提交后重启时按已存子 ID 读取，子任务键继续使用工作流运行 ID 和步骤序号。

budgetLimit 是版本指定的单次工作流累计预留上限，正整数，单位沿用平台账本微单位。已完成分支的预留额度不在本次流程中重复利用。只要一个新分支超限，整批回滚并以 BUDGET_EXCEEDED 结束。平台原有租户、应用、绑定预算同时生效。模拟费用 UNKNOWN 不代表零费用。

失败或超时子任务令父流程 FAILED，子任务取消令父流程 CANCELLED，父级超时为 TIMED_OUT。停止后不再推进，取消仍在队列的兄弟任务，执行中的兄弟收到取消请求，节点检查点保留 CANCEL_REQUESTED，最终回执以 children 为准。已结束的子任务不撤销。节点审计包括 WORKFLOW_CHILD_STARTED 与 WORKFLOW_NODE_CHANGED，含步骤键、状态、预留及可用的子 ID。终态审计记录汇总预留和适用的错误码。

回退需停止新进程并恢复迁移前 V22 数据库快照及配套程序。隔离演练库可直接销毁。不删除迁移历史，不让旧 Worker 领取图运行。复演与未验证边界见 [W03 证据](phase3/w03/README.md)。
