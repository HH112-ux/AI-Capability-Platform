# W02 本地联调契约

基线 e2ecbd1。启动 `bash dev/w02-local.sh`，默认 http://127.0.0.1:18082，API 前缀 `/api/v1/apps/product-a`。后台同源代理从 `target/w02/identities.json` 读取临时 JWT，键为 author、reviewer、outsider，值为裸 token。使用 Authorization Bearer 和 Content-Type application/json。禁止提交或向浏览器透出令牌。author（w02-author）保存、运行、查看、取消，reviewer（w02-reviewer）仅查看提案并决定，outsider 有审核 scope 但未具名，应被拒绝。工具与授权由夹具预置。

## 保存并发布

author POST /admin/workflows 一次保存即发布不可变 ACTIVE 版本，201 返回 WorkflowView，原字段加 workflowId、version、status、createdBy、createdAt，两个 schema 返回对象，steps 加 ordinal、bindingRevision。GET /workflows 返回数组，GET /workflows/{workflowKey}/versions/{version} 读取单版。使用以下完整 JSON，步骤和工具授权绑定工作流键、步骤键与工具版本。重复保存沿用 workflowKey。

```json
{
  "workflowKey":"order-draft",
  "name":"订单答复草稿",
  "description":"只生成草稿，不外发",
  "inputSchema":"{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"type\":\"object\",\"required\":[\"text\"],\"additionalProperties\":false,\"properties\":{\"text\":{\"type\":\"string\",\"minLength\":1}}}",
  "outputSchema":"{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"type\":\"object\",\"required\":[\"text\"],\"additionalProperties\":false,\"properties\":{\"text\":{\"type\":\"string\"}}}",
  "steps":[
    {"stepKey":"extract","capabilityId":"structured-extraction","capabilityVersion":1,"inputTemplate":{"text":{"$from":"input.text"},"fields":[{"name":"orderId","type":"string","description":"订单号","required":true}]}},
    {"stepKey":"draft","capabilityId":"text-generation","capabilityVersion":1,"inputTemplate":{"text":{"$from":"steps.extract.fields.orderId"}},"approval":{"toolKey":"draft-review","toolVersion":1,"target":"local-draft","ttlSeconds":300}}
  ]
}
```

## 运行与恢复

- author POST /workflows/order-draft/versions/{version}/runs 加 Idempotency-Key（每次新运行生成 UUID，重试复用），请求 `{"input":{"text":"orderId: A12345"}}`。202 返回 WorkflowRunView。记住 workflowRunId，刷新后 GET /workflows/runs/{workflowRunId}，每秒轮询。DELETE 同一路径取消。
- WorkflowRunView 字段为 workflowRunId、workflowKey、workflowVersion、status、currentStep（从 0 开始，成功为步骤数）、currentRunId、currentProposalId、stepResults（以步骤键索引的结果对象）、output、lastEventId、errorCode、errorMessage、createdAt、updatedAt、completedAt。空值按缺失处理。QUEUED / RUNNING / WAITING_APPROVAL 为非终态，SUCCEEDED / FAILED / TIMED_OUT / CANCELLED 为终态。
- author GET /workflows/runs/{workflowRunId}/children 返回已派发子任务数组，元素含 stepKey、runId、status、usage、output。usage 原样沿用子 Run，未知费用不可显示为零。GET /workflows/runs/{workflowRunId}/audit 返回事件数组，元素含 action、actor、createdAt。
- WAITING_APPROVAL 时 reviewer GET /tools/proposals/{currentProposalId}，核对 proposalId、workflowRunId、workflowStepKey、target、input、toolKey、toolVersion、requestedBy、expiresAt、status 和 requestHash。POST /tools/proposals/{proposalId}/decisions 仅传 `{"decision":"APPROVED","requestHash":"原样返回的64位摘要"}` 或 REJECTED，返回同形提案加 decidedBy、decidedAt。重复同意只取回执。决定后以流程状态为准。
- 负例包括 steps.extract.fields.missing 或后向引用（400），非具名审批（403），摘要不符或过期（409），无效运行输入（422）。审批不调用写端点。

## 本地复演与边界

准备 JDK 25、已缓存依赖的 Maven Wrapper、PostgreSQL 16 命令行和含 cryptography 的 Python 3。每次启动创建独立空库、回环签发器与离线模型桩。前端联调可用 W02_PORT 改端口，默认 18082。服务运行期间每 120 秒原子替换临时 JWT 文件，代理每次取当前值。Ctrl+C 退出后回收临时库和身份文件。不要把整个 target 目录作为静态网站或交付物。

| 命令 | 用途 |
| --- | --- |
| `bash dev/w02-local.sh` | 启动前端可实连的 JWT API，终端显示 W02 地址后使用 |
| `bash dev/w02-local.sh --check` | 随机端口，空库升级至 V22 后自动复演并退出 |
| `bash dev/w02-local.sh --check --upgrade` | 先用 Flyway 建至 V21，写入旧流程及步骤，再升至 V22，核对旧映射和默认无授权，复演同一组检查 |

- 绑定读取使用 author 的 capabilities.read。GET /capabilities 返回当前应用的生效绑定契约数组，GET /capabilities/{capabilityId}/versions/1 返回单项。夹具验证两个版本与列表一致，轮换前后 reviewer、outsider 均收到 403。
- 如需加入只读核对，在 draft 步骤内与 approval 同级增加 `"readTool":{"toolKey":"draft-check","toolVersion":1}`。审批通过后仅在进程内调用 `stub://echo`，核对返回值和原输入一致，调用回执、子 Run、预留和断点同事务提交。工具不执行写操作。审计 detail 带步骤、子任务或只读回执 ID，按当前应用和流程可见性过滤。GET /tools/invocations/{invocationId} 可读取本人的回执。
- V22 由隔离库管理员按工具 ID（固定应用和版本）、流程键、步骤键、能力版本、提交人、目标与审批人配置授权，见 dev/w02.py 的 seed。运行角色不能维护授权。审批人必须与提交人不同。缺少工作流授权时拒绝工具步骤，保留独立工具既有入口，已纳入工作流的工具禁止绕过流程直接调用。撤销请设置 enabled=false，保留原记录。未决定时撤权阻断决定，可取消或等待到期。已批准而未派发时重查失败会结束流程。已提交的子任务沿用既有取消与执行边界。
- GET /workflows/runs/{workflowRunId}/assessment/{datasetKey}/{revision} 需要流程和子任务读取权限及 platform.catalog.manage。仅自动测试用同一提交人的单独测评令牌，前端三种身份均不增加此权限。已成功的流程按派发顺序与同应用固定版本评测集逐项匹配，要求样本数和每步输入一致，复用原有 TaskScorers，返回含 runId、caseId、quality 的数组。无额外派发、计费或晋级。样例见 dev/w02.py 的 assess。
- `orderId: A12345` 对应提案输入 `{"text":"A12345"}`。text-generation 为原有确定性桩，草稿位返回“离线模型桩已收到请求：A12345”。该回显验证映射与派发，未测真实答复质量。用量为模拟估计，costStatus 为 UNKNOWN 时不将 costMicrounits 的占位零值解释为实际费用。

## 并发复现与回退

旧实现用 FOR UPDATE 锁住提案并等待绑定。恢复事务持绑定锁，在更新流程事件序号时需取得提案外键的 KEY SHARE 锁。新库和升级库均在 20 线程提交 40 次同意时复现 PostgreSQL deadlock detected 和 HTTP 500。修复后决定使用 FOR NO KEY UPDATE，仍串行化决定并与外键检查兼容，绑定按子任务准入的锁模式取得。复演同时覆盖同意与拒绝争抢、摘要错误、越权、拒绝、超时、取消、工具停用、批准后撤销提交步骤授权、只读授权、审批人权限及停用绑定。每轮检查提案与流程各一条决定审计、子任务数、每步调用次数、预留和结算行数。测试中用临时库触发器延后恢复，精确插入撤权操作。该触发器只在 --check 的临时库内使用。

回退本地候选时关闭夹具并丢弃临时 V22 库，使用 e2ecbd1 的 JAR 和独立空库重新运行基线。已有数据需恢复迁移前 V21 快照并配套旧 JAR。不要在 V22 库上删除迁移历史或直接启动旧版。此处只验证合成 V21 数据向前升级，未做生产数据降级、跨版本在途任务恢复或真实 IdP、供应商、费用验证。升级前已结束的流程没有 child_started 事件，不追补历史子任务。
