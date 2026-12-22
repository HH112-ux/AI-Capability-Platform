# R1 能力发布与执行

API 与 Worker 使用相同的部署产物。启动时 Spring 收集 `CapabilityExecutor`，由 `ExecutorRegistry` 校验契约并按执行器标识和版本注册。应用只能调用已激活的版本。默认数据仍只有生成和提取，问答按需发布和绑定。

| kind | 能力 ID | executor | 执行器版本 | 持久步骤 | 资源 |
|---|---|---|---|---|---|
| TEXT_GENERATION | text-generation | prompt-completion | 1 | generate | 聊天模型与系统提示词 |
| STRUCTURED_EXTRACTION | structured-extraction | structured-extraction | 1 | extract | 结构化模型与系统提示词 |
| KNOWLEDGE_ANSWER | knowledge-answer | extractive-answer | 1 | answer | 知识检索与引用可见性检查 |

## 发布与调用

下面示例从仓库根目录运行，使用本地开发应用 product-a 和已有知识空间 policy。每个租户只需发布一次，已发布时使用目录返回的版本。首次绑定使用 `expectedRevision=0`，更换绑定则使用当前修订号。发布和绑定需要 `platform.catalog.manage`。

```bash
app=http://localhost:8080/api/v1/apps/product-a
python3 - <<'PY' | curl -fsS "$app/admin/capabilities/releases" -H 'Content-Type: application/json' --data-binary @-
import json
from pathlib import Path
base = Path('src/main/resources/contracts')
print(json.dumps(dict(kind='KNOWLEDGE_ANSWER',
    inputSchema=(base / 'knowledge-answer-input.json').read_text(),
    outputSchema=(base / 'knowledge-answer-output.json').read_text(),
    executionPlan=dict(executor='extractive-answer', executorVersion=1),
    description='Extractive policy answers')))
PY

curl -fsS "$app/admin/apps/product-a/capabilities/knowledge-answer/versions/1/activate" \
  -H 'Content-Type: application/json' \
  -d '{"textModel":"unused","extractionModel":"unused","systemPrompt":"unused","maximumOutputTokens":32,"budgetLimit":1,"dailyBudgetLimit":1,"timeoutSeconds":30,"expectedRevision":0}'

curl -fsS "$app/capabilities/knowledge-answer/versions/1/runs" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: qa-001' \
  -d '{"input":{"spaceKey":"policy","question":"退款","topK":5},"mode":"SYNC"}'
```

v1 绑定请求仍要求填写模型字段。抽取式问答不消费这些字段，模型预留、结算和提供方尝试次数均为零。它沿用知识服务的检索配置和抽取算法，关闭可选本地模型选句。`topK` 默认 5，允许 1 到 20。没有可见证据时返回 `INSUFFICIENT_EVIDENCE`。原问答接口和知识空间、文档 ACL、索引修订的管理方式保持不变。

除 Run 权限外，问答提交、读取和评测还要求 `knowledge.read`。执行使用原租户、应用、主体与授权时间，JWT 过期后知识服务会拒绝访问。存储引用的结果在读取和幂等重放时按当前主体复查可见性，撤权或索引切换后可能收到 `KNOWLEDGE_EVIDENCE_CHANGED`。最近运行列表跳过不可访问的结果。评测沿用精确匹配，包含引用和修订号。

## 契约和升级边界

- 能力发布版本、`contractVersion` 与 `executorVersion` 分别定位租户发布记录、计划格式和部署实现。Schema 来自[契约目录](../src/main/resources/contracts)，发布时按 JSON 结构精确匹配注册版本。新增不兼容定义需注册新执行器版本，并保留旧版本供历史运行解析。
- `executionPlan` 必须指定 `executor` 和整数 `executorVersion`。编译器从该版本补齐唯一持久步骤、资源列表、计量方式、运行模式、尝试上限、效果和校验器。声明其他字段时必须与该版本的固定配置完全相符。未知键、未注册版本、任意步骤数组、流式开关和自定义重试均在发布前拒绝。一次逻辑尝试内仍执行原有提供方重试、回退与权限检查。
- V19 用 `contract_version=0` 标记存量发布，不改写计划、摘要或绑定。即使历史声明包含未执行的选项，恢复时也由原执行器按原始语义运行。新发布只走完整计划校验。更新时先停止旧写入和领取，再迁移、启动同版本 API 和 Worker，避免旧进程消费新计划。
- 扩展入口为 [CapabilityContract](../src/main/java/io/github/hh112ux/platform/kernel/CapabilityContract.java) 和 [CapabilityExecutor](../src/main/java/io/github/hh112ux/platform/kernel/CapabilityExecutor.java)。实现声明 Schema、结果、权限、错误及步骤，在每次外部调度前调用守卫，计量调用在输出校验前提交回执。评分通过 `matches` 扩展。领域查询通过专用端口执行。工具、审批和固定工作流仍使用各自的管理模型。
