# AI Capability Platform

[![CI](https://github.com/HH112-ux/AI-Capability-Platform/actions/workflows/ci.yml/badge.svg)](https://github.com/HH112-ux/AI-Capability-Platform/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

面向多产品部署的**开源通用 AI 能力平台**。项目按能力版本、应用绑定和持久化 Run 组织请求，当前包含文本生成、结构化提取、离线模型桩、Spring AI 模型适配器与可恢复文本流、预算账本、租约式 Worker、混合检索与引用问答、只读工具、工具提案审批和固定步骤工作流。当前主线先把这些产品能力、通用接入和内部真实使用做扎实，再根据实际使用补齐运维与生产部署能力。

当前正式开源源码版本为 **v0.3.0**（2026-12-22，tag `v0.3.0`），历史验证记录见 [v0.3.0 Release](https://github.com/HH112-ux/AI-Capability-Platform/releases/tag/v0.3.0)、[RC2 开源发布候选与部署自验说明](docs/production-readiness/rc2-candidate.md)和[发布候选验收与 Go/No-Go](docs/release-readiness.md)。历史上的 v0.2 阶段也已补发为 [v0.2.0 Release](https://github.com/HH112-ux/AI-Capability-Platform/releases/tag/v0.2.0)。

当前执行顺序、范围约束和阶段退出条件见[项目执行计划](docs/roadmap.md)，已经发生的工作与验证边界见[工程进度与下一步](docs/progress.md)。

已有运维与发布资料继续保留在[监控、指标与告警](docs/operations/monitoring.md)、[发布与回滚手册](docs/operations/release-and-rollback.md)、[备份与恢复手册](docs/operations/backup-restore.md)和[发布工程准入证据](docs/production-readiness/release-engineering.md)。它们属于后续可复用资产，不作为当前开源与内部试用的阻塞项。

当前 `codex/v0.4-integration` 的 R0 最小范围包含默认 PostgreSQL 的通用对象内容存储、数据库租约异步上传任务、解析器 SPI 和 OpenAPI 3.1 契约，尚未发布为 v0.4.0。通知投递、保留期清理、对象生命周期、S3/本机文件存储、Helm/Kustomize、发行签名流水线以及模型、嵌入和 IdP 事件源 SPI 保留在 `codex/v0.4-deferred-assets`，不进入本次最小版本。

## 本地启动

需要 JDK 25、Docker Compose 和 OpenSSL。Maven 通过仓库中的 Wrapper 下载并固定版本，Java 源码和字节码目标为 21。

```bash
cp .env.example .env
```

将 `.env` 中三个密码替换为独立随机值。macOS 和 Linux 可以分别运行以下命令生成密码并粘贴到对应行。

```bash
openssl rand -hex 24
```

构建镜像并启动 PostgreSQL、API 和独立 Worker。

```bash
docker compose up --build -d
docker compose ps
```

API 可在 `http://localhost:8080` 访问。健康状态位于 `/actuator/health`，业务健康检查位于 `/api/v1/health`。PostgreSQL 仅监听本机 `127.0.0.1:54329`。

首次初始化时，Compose 会用独立迁移账号运行 Flyway。后续启动可执行 `docker compose up -d`。查看服务日志可执行 `docker compose logs -f api`，停止服务可执行 `docker compose down`。数据库文件保存在名为 `ai-capability-platform_postgres-data` 的 Docker 卷里，保留数据时不要执行 `docker compose down -v`。

OpenAPI 3.1 描述可从 `http://localhost:8080/v3/api-docs` 获取，仓库快照为 `docs/openapi/platform-v1.json`。Compose 默认关闭 API 进程内的异步入库 Worker，由独立 Worker 处理排队任务；直接运行 JAR 时可设置 `PLATFORM_INGESTION_ENABLED=true` 启用。

默认配置使用开发身份和确定性离线模型桩。开发身份仅供本地联调，两个示例应用是 `product-a` 和 `product-b`。切换到 JWT 之前需要设置 `PLATFORM_SECURITY_MODE=jwt`、有效的 `PLATFORM_SECURITY_ISSUER_URI` 和符合平台租户、应用、主体及 scope 契约的令牌。接入 OpenAI 兼容端点时设置 `PLATFORM_MODEL_MODE=openai`、`PLATFORM_MODEL_API_KEY`、`PLATFORM_MODEL_BASE_URL` 和 `PLATFORM_MODEL_NAME`。真实模型与目标 IdP 需分别在对应环境验证。

首次部署后可以用 curl 验证离线模型路径。

```bash
curl -sS http://localhost:8080/api/v1/apps/product-a/capabilities

curl -sS http://localhost:8080/api/v1/apps/product-a/capabilities/text-generation/versions/1/runs \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: local-text-run-001' \
  -d '{"input":{"text":"为一笔订单生成简短确认语"},"mode":"sync"}'
```

能力目录和管理员接口仅对相应应用 scope 开放。示例开发身份赋予 `product-a` 管理权限，`product-b` 只包含普通能力调用权限。

## JWT 接入与排查

在 API 进程设置 `PLATFORM_SECURITY_MODE=jwt`、`PLATFORM_SECURITY_ISSUER_URI` 和 `PLATFORM_SECURITY_AUDIENCE`。发行方需提供 OIDC 发现文档和签名公钥，使用 HTTPS，仅本机测试允许 HTTP 的 127.0.0.1。受众默认 `ai-capability-platform`，需与目标 IdP 为此 API 分配的值一致。启用新版前检查已有令牌是否包含该受众、过期时间和签发时间 `iat`。

| 令牌字段 | 约束 |
|---|---|
| `iss`、`aud`、`exp` | 发行方匹配，受众包含配置值，令牌有过期时间且在有效期内 |
| `iat` | 必须存在。不能晚于平台时钟 60 秒以上，且必须早于 `exp` |
| `tenant_id`、`app_id` | 非空字符串，各最多 128 个字符。两者必须对应已启用的租户和应用，应用必须匹配请求路径 |
| `sub` | 非空主体，最多 256 个字符。三个身份字段均不允许通配符值 `*`、控制字符或首尾空白 |
| `scope` 或 `scp` | 使用 Spring Security 的标准作用域映射，建议只发送一个字段 |
| `platform_scopes` | 可选追加权限，接受空格分隔的字符串或字符串数组。由可信发行方授予 |

业务接口使用 `Authorization: Bearer`。401 时检查签名、发行方、受众、有效期、签发时间和身份字段。403 时检查应用路径、租户与应用启用状态、个人访问决定和所需权限。知识列表和检索会过滤不可见内容，管理权限本身不授予文档读取权。审批要求同时具备 `tools.read` 和 `tools.review`，需要分人复核时由 IdP 分离提交和审批权限。

可运行 `./mvnw -Dtest=JwtIsolationIntegrationTest test` 验证本机发现、签名令牌和隔离数据库。此测试不连接目标 IdP。切换生产环境前仍需验证实际令牌映射、公钥轮换和停用传播。

### 个人撤权与恢复

具有 `platform.access.manage` 的主体可在指定应用内查询或变更个人访问决定：

```bash
curl -X PUT http://localhost:8080/api/v1/apps/product-a/admin/access/subjects/alice \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"blocked":true,"reason":"security incident"}'
```

恢复时把 `blocked` 设为 `false`。查询使用同一路径的 `GET`。决定追加保存并写入 `SUBJECT_ACCESS_REVOKED` 或 `SUBJECT_ACCESS_RESTORED` 审计事件，不能就地改写历史决定。被撤权主体的后续 API 请求返回 `403 SUBJECT_ACCESS_REVOKED`，现有 Run 和工作流 SSE 会关闭连接。恢复后，撤销前签发的旧令牌收到 `403 SUBJECT_ACCESS_STALE`，恢复前创建、恢复后才执行的任务以 `SUBJECT_ACCESS_STALE` 错误码结束，需要重新认证并提交新工作。使用恢复后的新令牌或恢复后新建任务可正常执行。

个人访问决定按租户、应用和主体隔离。该接口只阻断该主体继续使用平台，不删除其历史创建的文档、评测集或其他持久数据。目标 IdP 的协议确认、真实接入和时延验收要求见[身份、权限与在线撤权](docs/production-readiness/identity-access.md)。

v0.3.0 补充了受控 IdP 撤权 Webhook 连接器。启用 `PLATFORM_IDP_SYNC_ENABLED=true` 并通过运行时注入配置当前及可选上一轮 HMAC-SHA256 密钥后，IdP 可向 `POST /api/v1/integrations/idp/revocation-events` 发送签名的 `REVOKE`/`RESTORE` 事件。入口不需要业务 JWT，而是强制核对 `X-IdP-Key-Id`、`X-IdP-Timestamp`、`X-IdP-Event-Id` 与 `X-IdP-Signature: v1=<hex>`；V16 保存事件唯一标识、来源序号、内容指纹与接收时间，重复事件幂等返回，乱序旧事件仅留审计而不覆盖较新决定，同标识不同内容返回 409。签名、防重放窗口、字段规则、重试语义与指标见[IdP 撤权同步](docs/production-readiness/idp-sync.md)。真实目标 IdP 的协议确认、密钥托管与传播时延仍需部署方在自身环境实测。

### 令牌过期、应用停用与任务恢复

- JWT 到达 `exp` 后不再受理。Run 与工作流 SSE 按批检查租户、应用和当前主体的访问决定，发送时检查令牌期限，失效时关闭连接。使用新令牌和最后收到的 `Last-Event-ID` 续读。同步等待返回前也会复核，无法确认结果时请沿用原幂等键。
- 订阅令牌过期不取消已受理任务。Worker 在提交模型请求、执行评测样本、创建工作流审批或提交子任务前，使用任务创建时间和原提交主体复查数据库中的租户、应用与个人访问决定。发现停用时用 `APPLICATION_INACTIVE` 结束相应任务，发现个人撤权或陈旧工作时使用 `SUBJECT_ACCESS_REVOKED` 或 `SUBJECT_ACCESS_STALE`。已发出的外部请求不能撤回。
- Worker 不保存用户令牌。公钥轮换测试覆盖新密钥 ID 触发刷新后的验签，不能据此推断目标 IdP 的缓存与旧密钥最终失效时长。生产环境需同步 IdP 与平台时钟，并测量目标 IdP 的撤权传播时延、失败策略和审计链路。

### 健康探针、指标与停机

- `/actuator/health`、`/actuator/health/liveness` 和 `/actuator/health/readiness` 可匿名用于存活与就绪探测，不返回组件细节。`/actuator/prometheus` 已启用 Prometheus 格式，包含 JVM、HTTP、解析隔离、文件扫描、任务积压、最老任务年龄、过期租约和 Worker 心跳指标，例如 `knowledge_parser_available`、`knowledge_scan_available`、`knowledge_scan_rejected_total`、`knowledge_scan_duration_seconds`、`platform_work_backlog` 与 `platform_worker_active`。开发模式允许本地读取；JWT 模式要求专用 Bearer 令牌在标准 `scope` 中包含 `platform.metrics.read`，缺少令牌返回 401，普通业务令牌返回 403。生产抓取应使用独立监控身份并限制管理端点网络来源。
- API 和 Worker 收到终止信号后先停止领取新任务，Worker 在已领取任务排空期间继续续租。已受理的 Run、工作流和评测最多等待 30 秒完成，超出后再强制中断并最多等待 5 秒，避免停机时丢失续租或过早中断可完成工作。Web 请求优雅停机窗口同为 30 秒；Compose 为 API 和 Worker 设置 `init`、`restart: unless-stopped` 与 75 秒停止宽限期，覆盖 Web 排空和 Worker 回收。部署到其他编排平台时应设置不低于该值且与任务时长匹配的终止宽限期。
- `PLATFORM_RUNTIME_MAXIMUM_PARALLEL_RUNS` 控制单个 Worker 进程同时执行的 Run 数，默认 8，有效范围为 1 到 256，可由 Compose Worker 注入。停机等待只保证进程内排空，外部调用已经发出但结果未知时仍依赖原有尝试记录、幂等重试和租约接管规则核对。

### 生产配置失败保护

设置 `PLATFORM_ENVIRONMENT=production` 后，API 与 Worker 都会在启动阶段执行严格校验。开发身份、`stub` 模型或向量、缺少云端模型密钥、非 HTTPS 或回环 IdP/CORS、云端模型零费率、未启用 clamd 或隔离解析器套接字、工具主机通配符、过小数据库连接池以及不安全的观测间隔都会使进程拒绝启动。错误只报告配置键，不回显秘密值。默认 `development` 保留本地离线联调便利，不能用于生产。完整清单、指标语义与告警见[发布与回滚手册](docs/operations/release-and-rollback.md)和[监控、指标与告警](docs/operations/monitoring.md)。

## HTTP 契约

| 方法 | 路径 | 用途 |
|---|---|---|
| `GET` | `/api/v1/apps/{applicationId}/capabilities` | 查看应用可用能力与输入输出 Schema |
| `GET` | `/api/v1/apps/{applicationId}/capabilities/{capabilityId}/versions/{version}` | 查看指定版本的有效契约 |
| `POST` | `/api/v1/apps/{applicationId}/capabilities/{capabilityId}/versions/{version}/runs` | 提交 `SYNC` 或 `ASYNC` Run，必须提供 `Idempotency-Key` |
| `GET` | `/api/v1/apps/{applicationId}/runs/{runId}` | 查询状态、结果、校验和用量 |
| `GET` | `/api/v1/apps/{applicationId}/runs/{runId}/events` | 读取 SSE 事件，使用 `Last-Event-ID` 续接 |
| `DELETE` | `/api/v1/apps/{applicationId}/runs/{runId}` | 取消排队或运行中的任务 |
| `GET` | `/api/v1/apps/{applicationId}/admin/capabilities` | 查看租户已发布版本 |
| `POST` | `/api/v1/apps/{applicationId}/admin/capabilities/releases` | 发布已注册执行器支持的能力版本 |
| `GET` | `/api/v1/apps/{applicationId}/admin/access/subjects/{subjectId}` | 查询应用内个人访问决定 |
| `PUT` | `/api/v1/apps/{applicationId}/admin/access/subjects/{subjectId}` | 追加个人撤权或恢复决定 |
| `POST` | `/api/v1/apps/{applicationId}/admin/apps/{targetApplicationId}/capabilities/{capabilityId}/versions/{version}/activate` | 为目标应用启用新的绑定修订 |
| `POST` | `/api/v1/apps/{applicationId}/admin/apps/{targetApplicationId}/capabilities/{capabilityId}/versions/{version}/rollback` | 回滚到指定绑定修订 |
| `POST` | `/api/v1/apps/{applicationId}/admin/apps/{targetApplicationId}/capabilities/{capabilityId}/versions/{version}/candidates` | 创建待评测绑定候选 |
| `POST` | `/api/v1/apps/{applicationId}/admin/apps/{targetApplicationId}/capabilities/{capabilityId}/versions/{version}/promote` | 通过评测门禁后提升候选为生效绑定 |
| `POST` | `/api/v1/apps/{applicationId}/admin/evaluations/datasets` | 创建应用隔离的版本化评测集 |
| `GET` | `/api/v1/apps/{applicationId}/admin/evaluations/datasets` | 列出评测集版本 |
| `POST` | `/api/v1/apps/{applicationId}/admin/evaluations/runs` | 固定能力和绑定快照并启动评测 |
| `GET` | `/api/v1/apps/{applicationId}/admin/evaluations/runs/{evaluationRunId}` | 查询评测状态、得分和发布资格 |
| `GET` | `/api/v1/apps/{applicationId}/admin/evaluations/runs/{evaluationRunId}/results` | 查询逐样本评测结果、任务评分与用量 |
| `POST` | `/api/v1/apps/{applicationId}/admin/evaluations/runs/{evaluationRunId}/results/{caseId}/review` | 提交一次使用者复核 |
| `POST` | `/api/v1/apps/{applicationId}/admin/knowledge/spaces` | 创建知识空间 |
| `GET` | `/api/v1/apps/{applicationId}/knowledge/spaces` | 列出知识空间与生效索引代次 |
| `POST` | `/api/v1/apps/{applicationId}/admin/knowledge/{spaceKey}/documents` | 新增或更新文本文档修订 |
| `GET` | `/api/v1/apps/{applicationId}/knowledge/{spaceKey}/documents` | 列出当前文档修订 |
| `DELETE` | `/api/v1/apps/{applicationId}/admin/knowledge/{spaceKey}/documents/{sourceKey}` | 删除文档并阻断后续检索 |
| `POST` | `/api/v1/apps/{applicationId}/admin/knowledge/{spaceKey}/indexes/{targetRevision}/activate` | 按预期当前代次切换生效索引 |
| `POST` | `/api/v1/apps/{applicationId}/knowledge/{spaceKey}/search` | 在生效索引内检索可读片段 |
| `POST` | `/api/v1/apps/{applicationId}/admin/knowledge/{spaceKey}/files` | 上传原件和解析文本 |
| `POST` | `/api/v1/apps/{applicationId}/admin/knowledge/{spaceKey}/upload-tasks` | 异步上传原件并返回 `202`、`Location` 和任务状态，必须提供 `Idempotency-Key` |
| `GET` | `/api/v1/apps/{applicationId}/knowledge/{spaceKey}/upload-tasks/{taskId}` | 查询异步入库任务状态和唯一文档修订 |
| `POST` | `/api/v1/apps/{applicationId}/admin/knowledge/{spaceKey}/upload-tasks/{taskId}/cancel` | 取消排队或运行中的异步入库任务 |
| `POST` | `/api/v1/apps/{applicationId}/admin/knowledge/{spaceKey}/upload-tasks/{taskId}/retry` | 重新排队失败或取消的异步入库任务 |
| `GET` | `/api/v1/apps/{applicationId}/knowledge/{spaceKey}/documents/{documentId}/file` | 下载当前修订原件 |
| `PUT` | `/api/v1/apps/{applicationId}/admin/knowledge/{spaceKey}/documents/{documentId}/acl` | 替换主体读取名单 |
| `POST` | `/api/v1/apps/{applicationId}/admin/knowledge/{spaceKey}/embeddings` | 向量化一批缺失片段 |
| `POST` | `/api/v1/apps/{applicationId}/knowledge/{spaceKey}/answers` | 提取带引用的原文句子 |
| `POST` | `/api/v1/apps/{applicationId}/admin/knowledge/{spaceKey}/retrieval-evaluations` | 评测标注来源的召回和排名 |
| `POST` | `/api/v1/apps/{applicationId}/admin/tools` | 注册只读或提案工具版本 |
| `GET` | `/api/v1/apps/{applicationId}/tools` | 列出可用工具和效果类型 |
| `GET` | `/api/v1/apps/{applicationId}/tools/{toolKey}/versions/{version}` | 查看工具契约 |
| `DELETE` | `/api/v1/apps/{applicationId}/admin/tools/{toolKey}/versions/{version}` | 停用工具版本 |
| `POST` | `/api/v1/apps/{applicationId}/tools/{toolKey}/versions/{version}/invocations` | 幂等执行只读工具调用 |
| `GET` | `/api/v1/apps/{applicationId}/tools/invocations/{invocationId}` | 查询工具调用回执 |
| `POST` | `/api/v1/apps/{applicationId}/tools/{toolKey}/versions/{version}/proposals` | 创建提案，必须提供 `Idempotency-Key` |
| `GET` | `/api/v1/apps/{applicationId}/tools/proposals?limit=25` | 按到期先后列出待审摘要，最多 100 条 |
| `GET` | `/api/v1/apps/{applicationId}/tools/proposals/{proposalId}` | 查询提案参数、摘要、有效期和审批结果 |
| `POST` | `/api/v1/apps/{applicationId}/tools/proposals/{proposalId}/decisions` | 记录批准或拒绝决定 |
| `POST` | `/api/v1/apps/{applicationId}/admin/workflows` | 注册固定顺序工作流版本 |
| `GET` | `/api/v1/apps/{applicationId}/workflows` | 列出工作流版本 |
| `GET` | `/api/v1/apps/{applicationId}/workflows/{workflowKey}/versions/{version}` | 查看步骤、绑定修订和输入映射 |
| `POST` | `/api/v1/apps/{applicationId}/workflows/{workflowKey}/versions/{version}/runs` | 启动工作流，必须提供 `Idempotency-Key` |
| `GET` | `/api/v1/apps/{applicationId}/workflows/runs/{workflowRunId}` | 查询步骤进度、当前子 Run 和结果 |
| `GET` | `/api/v1/apps/{applicationId}/workflows/runs/{workflowRunId}/events` | 使用 SSE 读取工作流事件，支持 `Last-Event-ID` 续接 |
| `DELETE` | `/api/v1/apps/{applicationId}/workflows/runs/{workflowRunId}` | 取消工作流并取消当前子 Run |

同一个键和规范化请求会返回同一 Run。请求体改变时返回 `409 IDEMPOTENCY_CONFLICT`。Run 结果通过 `status`、`outcome`、`validation`、`usage`、`errorCode` 表达。结构化提取包含原文偏移和字段级 `FOUND` 或 `MISSING` 依据。

### 真实模型与本地引用选择

API 与 Worker 使用相同的模式和模型名。示例绑定初始为 `local-deterministic`，切换配置后还需用上方绑定激活接口为每个能力指定模型。请在隔离环境使用新绑定，保留原绑定修订便于回滚。

| 模式 PLATFORM_MODEL_MODE | PLATFORM_MODEL_NAME | 连接与凭据 |
|---|---|---|
| deepseek | deepseek-v4-flash | 固定通过 HTTPS 调用 api.deepseek.com/chat/completions。只通过运行时秘密注入 PLATFORM_MODEL_API_KEY |
| ollama | qwen3.5:9b-mlx | 固定访问 127.0.0.1:11434/api/chat，不附加密钥。Java 进程与 Ollama 在同一主机运行 |

模型调用默认执行有界可靠性策略：`PLATFORM_MODEL_RETRY_ATTEMPTS` 默认 `2`（允许 `0–3`），`PLATFORM_MODEL_RETRY_BACKOFF` 默认 `250ms`，`PLATFORM_MODEL_MAXIMUM_RETRY_BACKOFF` 默认 `5s`。只重试 `408`、`425`、`429`、`5xx`、超时和 I/O 失败；退避遵守 `Retry-After` 和整个 Run 截止时间，等待时释放并发槽。`PLATFORM_MODEL_FALLBACK_NAME` 可指定同一供应商的备用模型，必须位于已发布 `allowedModels` 中；Ollama 拒绝云端模型，离线桩不允许 fallback。与参数错误、鉴权失败或其他永久失败一样，工具、审批和流程动作不会被重试。

模型费率可覆盖全局输入/输出费率：`PLATFORM_BILLING_MODEL_RATES="deepseek-chat=140000/280000;qwen3.5:9b-mlx=0/0"`，数值单位为每百万 token 的货币 microunits，模型名应替换为实际发布名称。显式 `0/0` 表示已确认免费，未命中的模型回退到 `PLATFORM_BILLING_INPUT_RATE` / `PLATFORM_BILLING_OUTPUT_RATE`；无价格时 `pricingConfigured=false` 且 `estimated=true`。Run 的 `usage` 还会返回 `requestedModel`、`providerAttempts`、`failedProviderAttempts`、`fallbackUsed`、`degraded` 和 `failureCodes`，估算用量不能作为最终账单。

在空库中分别向 `/api/v1/apps/product-a/admin/apps/product-a/capabilities/{capabilityId}/versions/1/activate` 提交下方 JSON，能力名为 `text-generation` 和 `structured-extraction`。云端联调时将两个模型字段都改为云端模型名。已有绑定须按实际修订设置 expectedRevision。

```json
{"textModel":"qwen3.5:9b-mlx","extractionModel":"qwen3.5:9b-mlx","systemPrompt":"Follow the user request. Extract only explicit facts for structured tasks.","maximumOutputTokens":512,"budgetLimit":50000000,"dailyBudgetLimit":50000000,"timeoutSeconds":90,"expectedRevision":1}
```

在 Ollama 模式下，向知识问答接口提交 `{"question":"退款期限是多少天？","localSelection":true}` 可让本机模型从最多三条原文证据中选择一条。平台复查检索权限和代次后返回摘录和偏移。无有效选择时拒答。默认关闭该选项。此同步选择没有独立 Run 账本，仅供内部联调。向量服务单独配置，处理敏感数据时请使用本地向量模式。

### 知识服务联调

默认仅用 PostgreSQL 全文检索、短语和中文双字匹配。要验证混合检索，在启动 API 前设置 `PLATFORM_KNOWLEDGE_EMBEDDING_MODE=stub`，在空库执行以下命令。离线桩用于验证流程，质量评测需换成目标模型。

```bash
app=http://localhost:8080/api/v1/apps/product-a
json='Content-Type: application/json'
curl -fsS "$app/admin/knowledge/spaces" -H "$json" -d '{"spaceKey":"faq"}'
printf '退款期限为七天。' | curl -fsS "$app/admin/knowledge/faq/files?restricted=true" -F sourceKey=refund -F 'file=@-;filename=refund.md'
curl -fsS -X POST "$app/admin/knowledge/faq/embeddings"
curl -fsS "$app/knowledge/faq/search" -H "$json" -d '{"query":"退款","topK":5}'
curl -fsS "$app/knowledge/faq/answers" -H "$json" -d '{"question":"退款期限是多少？"}'
curl -fsS "$app/admin/knowledge/faq/retrieval-evaluations" -H "$json" -d '{"samples":[{"query":"退款","expectedSourceKeys":["refund"]}]}'
```

异步上传使用同一空间和身份授权，不返回预签名地址。请求必须提供 `Idempotency-Key`；同一主体在同一空间重复使用相同键和相同内容时返回原任务，改变请求内容返回 `409`。任务状态为 `QUEUED`、`RUNNING`、`SUCCEEDED`、`FAILED` 或 `CANCELLED`，成功结果绑定唯一文档修订。Worker 通过数据库租约领取、续租和接管任务，先扫描再解析，并在租约代次仍有效时原子发布文档；解析或扫描失败按错误类型自动重试或终结，取消会阻止尚未发布的提交。

```bash
printf '退款期限为七天。' | curl -sS -D - -o /tmp/upload-task.json \
  -X POST "$app/admin/knowledge/faq/upload-tasks" \
  -H 'Idempotency-Key: refund-async-001' \
  -F sourceKey=refund-async -F 'file=@-;filename=refund.md'
curl -fsS "$app/knowledge/faq/upload-tasks/<taskId>"
```

- 支持 PDF 文本层、DOC、DOCX、UTF-8 Markdown 和 TXT。原件上限 10 MiB，文本上限 100 万个 UTF-16 单元。原件默认存入 PostgreSQL 通用对象表，下载时校验大小和 SHA-256，并兼容 v0.3 的 `knowledge_file_objects` 旧数据。上传前置扫描可选，解析默认在每个文件独立的子 JVM 中执行，也可启用下方隔离解析服务。异步任务与原件当前不自动清理，保留期回收和对象生命周期留待后续运维阶段；不包含 OCR 或历史文件重扫。
- 文本和文件写入都支持 `?restricted=true`，在同一事务内设为仅写入者可读。省略时新文档在应用内共享，更新保留已有 ACL。管理者可 PUT `{"applicationWide":false,"readers":["subject-id"]}`，空名单撤销全部读取，恢复共享用 `{"applicationWide":true,"readers":[]}`。读取还需要 `knowledge.read`。撤权和删除立即影响后续列表、下载、检索和问答，不清除历史存储。
- 写入和删除自动激活新代次。未变更修订复用片段和向量。手动切换需匹配预期代次，旧代次隐藏已过期修订。向量化需同时有 `knowledge.manage` 和 `knowledge.read`，每次最多处理 32 个可读片段，重复调用直到 `hasMore=false`。尚无向量时仍可检索。
- 问答最多引用三份来源，`startOffset` 和 `endOffset` 为解析文本的 UTF-16 左闭右开区间。缺证返回 `INSUFFICIENT_EVIDENCE`。评测一次最多 20 个样本，返回 Recall@K、MRR@K、命中率和空结果率。
- 本机 Ollama 可与 API 的 Java 进程在同一主机直接联调。设置 `PLATFORM_KNOWLEDGE_EMBEDDING_MODE=ollama` 和 `PLATFORM_KNOWLEDGE_EMBEDDING_MODEL=embeddinggemma-2:740m`，保持向量密钥为空。固定访问 `http://127.0.0.1:11434/api/embed`，容器内回环地址无法访问宿主机。仅接受 768 维输出，补零至 1536 维再归一化，按模型名隔离。安装模型后可运行 `./mvnw -Dknowledge.test.ollama=true -Dtest=KnowledgeAnswerIntegrationTest test`，也可叠加下方扩展镜像参数。
- OpenAI 兼容向量服务需设置 `PLATFORM_KNOWLEDGE_EMBEDDING_MODE=openai` 及同前缀的 `MODEL`、`ENDPOINT`、`KEY`。仅向获批的 HTTPS 服务发送片段和查询，要求返回 1536 维向量。向量调用独立于聊天模型，不经过 Run 账本。
- 普通 PostgreSQL 使用数组精确计算。启用 pgvector 时，在独立新环境使用带扩展的 PostgreSQL 18 镜像（Compose 变量 `PLATFORM_POSTGRES_IMAGE`），由数据库管理员在 V13 前执行 `CREATE EXTENSION vector WITH SCHEMA public`。V13 会创建 HNSW 表达式索引。扩展集成测试可执行 `./mvnw -Dknowledge.test.image=pgvector/pgvector:pg18 -Dtest=KnowledgeAnswerIntegrationTest test`。

### 文件上传前置扫描

默认 `PLATFORM_KNOWLEDGE_SCAN_MODE=disabled`，仅用于可信文件联调。启用 `clamd` 后，API 读取大小受限的上传内容，用本机 Unix 套接字按 [ClamD INSTREAM 协议](https://docs.clamav.net/manual/Usage/ClamdProtocol.html) 发送原始字节。仅在明确通过后解析同一份字节并保存原件。扫描不覆盖直接写入的文本文档或已入库的历史文件。

- 直接运行 JAR 时设置 `PLATFORM_KNOWLEDGE_SCAN_MODE=clamd` 和 `PLATFORM_KNOWLEDGE_SCAN_SOCKET=/run/clamav/clamd.ctl`。路径须绝对且 API 运行账号可连接。
- 在安装 clamd 的 Linux 主机上，确认专用目录中存在 `clamd.ctl`，可通过 `CLAMD_SOCKET_DIRECTORY` 指定该目录。运行 `docker compose -f compose.yaml -f compose.clamd.yaml up -d --build`。覆盖配置只给 API 挂载目录，不安装扫描引擎或更新特征库。
- 容器化 clamd 可从 [ops/security/clamd](ops/security/clamd/Dockerfile) 构建并运行 `docker compose -f compose.yaml -f compose.clamd-container.yaml up -d --build`。容器使用非 root、只读根文件系统、无网络、丢弃全部 Linux 能力、禁用提权、独立日志卷和 CPU、内存、PID、临时目录限制，健康检查通过真实 `clamdscan --ping`。基础镜像必须使用批准摘要，特征库随镜像刷新。受控刷新流程与验证边界见[文件安全说明](ops/security/README.md)。
- `PLATFORM_KNOWLEDGE_SCAN_TIMEOUT` 默认 10 秒，范围 1 毫秒到 2 分钟。`PLATFORM_KNOWLEDGE_SCAN_CONCURRENCY` 默认 4，范围 1 到 32。请核对扫描服务的上传与解压限制，保证覆盖允许的文件范围。
- 命中时返回 422 `FILE_REJECTED`。容量不足返回 503 `FILE_SCAN_BUSY`。无连接、超时或响应不完整返回 503 `FILE_SCAN_UNAVAILABLE`。以上情况均不进入解析或知识索引。
- 镜像构建后可运行 `python3 dev/check-clamd.py --image <API镜像> --clamd-image <扫描镜像>` 验证真实 ClamAV 特征库、EICAR 拒绝、无部分写入、停机 fail-closed、恢复、指标与容器限额。脚本使用临时资源和随机口令，不读取 `.env`。

### 隔离解析服务

默认 `PLATFORM_KNOWLEDGE_PARSER_SOCKET` 为空，API 为每个文件启动一个独立的 `--parse-once` 子 JVM，限制堆、直接内存和可用 CPU，关闭性能数据与日志输出，清空子进程环境并在完成后回收进程。解析失败、超时或子进程异常退出不会复用该进程，也不会写入原件或知识索引。

- 直接运行 JAR 时可通过 `PLATFORM_KNOWLEDGE_PARSER_TIMEOUT` 调整超时（默认 15 秒，范围 100 毫秒到 2 分钟），通过 `PLATFORM_KNOWLEDGE_PARSER_CONCURRENCY` 调整并发（默认 2，范围 1 到 8），通过 `PLATFORM_KNOWLEDGE_PARSER_HEAP_MB` 调整子 JVM 堆上限（默认 192 MiB，范围 64 到 512 MiB）。设置非空的 `PLATFORM_KNOWLEDGE_PARSER_SOCKET` 时，子 JVM 切换为通过绝对路径 Unix 套接字连接解析服务。
- 解析服务入口为同一 JAR 的 `--parser-server`。`docker compose -f compose.yaml -f compose.parser.yaml up -d --build` 会启动无网络、非 root、只读根文件系统、丢弃全部 Linux 能力、启用自定义 seccomp 并设置 CPU、内存、直接内存、PID 与禁执行临时目录上限的 `parser` 容器。API 通过私有卷只读连接服务，并等待套接字健康后启动；该服务内部仍为每个文件启动独立子 JVM，默认最多同时解析 2 个文件。Linux 主机可加载 [AppArmor profile](ops/security/apparmor/ai-capability-platform-parser) 后叠加 `-f compose.parser-apparmor.yaml`。与扫描覆盖配置叠加时使用 `docker compose -f compose.yaml -f compose.parser.yaml -f compose.clamd-container.yaml up -d --build`。
- 格式错误仍返回 422 `INVALID_KNOWLEDGE_FILE`，内容超限返回 413 `KNOWLEDGE_FILE_TOO_LARGE`。并发已满返回 503 `PARSER_BUSY`，超过时限返回 503 `PARSER_TIMEOUT`，连接、协议、启动或退出异常返回 503 `PARSER_UNAVAILABLE`。解析器可用性不阻断非文件接口，`/actuator/health` 保持 `UP`。镜像构建后可运行 `python3 dev/check-parser.py <镜像名>`，在临时项目、随机口令和独立卷中验证错误文件、解析器停机、无写入、健康状态与重启恢复，脚本退出时清理资源。
- 子 JVM 模式只提供 JVM 资源限制和环境清理。Compose 参考配置叠加容器、seccomp 和目标 Linux 主机的 AppArmor，每个文件仍在共享解析容器命名空间内启动独立子 JVM。运行 `python3 dev/check-file-hardening.py --image <镜像>` 验证真实 AppArmor 拒绝、seccomp 网络拒绝、压缩炸弹、条目与文本上限、并发耗尽、解析器停机无写入和恢复。目标环境仍需验收容量、长稳、集中日志和更广的恶意样本集。异步入库任务复用同一解析器 SPI、扫描和失败关闭边界；当前未交付 OCR 或历史文件重扫。

### 对照评测

向 `POST /api/v1/apps/{applicationId}/admin/knowledge/{spaceKey}/retrieval-comparisons` 提交与单次评测相同的标注。需要知识管理与读取权限。先完成当前调用者可见片段的向量化，空索引、禁用向量或缺少向量时会返回 409。

```bash
curl -fsS "$app/admin/knowledge/faq/retrieval-comparisons" -H "$json" \
  -d '{"topK":5,"samples":[{"query":"退款期限","expectedSourceKeys":["refund"]}]}'
```

`lexical` 与 `hybrid` 各返回 `metrics`、`p95Millis` 与按批次样本顺序排列的 `sampleLatenciesMillis`。两条路径使用相同的权限、词项处理和重排规则，混合路径额外执行查询向量化和向量召回。按样本交替执行，耗时包含各自检索调用，不含权限覆盖预检与评测打分。单次最多 20 条样本；运行中空间代次或 ACL 变化须重新评测。响应不包含查询和文档原文，使用远程向量服务时查询仍会发送给该服务。

### 模型质量与成本评测

`dev/check-model-readiness.py` 接受目标标注语料 JSON 或 JSONL，可用同一套分母比较 DeepSeek 与本地 Ollama，并生成不含查询、正文、回答原文、令牌或供应商请求 ID 的 `model-readiness.json` 与 `model-readiness.md`。检索部分覆盖词项/混合 Recall@K、MRR@K、命中率、空结果率和 P50/P95/P99；问答部分检查引用覆盖、精确率、拒答、UTF-16 偏移与标注摘录；能力部分检查字段值、原文依据区间、token、估算费用、重试和降级。

语料必须声明 `classification` 为 `smoke`、`synthetic` 或 `target`。只有带来源与负责人声明、门槛、干净 Git 提交和完整对账的 `target` 语料才可能得到 `AUTOMATED_TARGET_GATE_PASSED`；该状态仍不授予生产发布权限。本地 Ollama 没有供应商请求标识，只有在精确模型费率配置为 `0/0`、费用与用量均为确认值且金额为零时，才可用同币种、空 `entries` 的账单声明完成零费用对账。示例与对账格式见[模型质量、成本与可靠性准入证据](docs/production-readiness/model-quality.md)。合成夹具 `dev/fixtures/model-readiness-smoke.json` 只用于契约测试：

```bash
python3 -m unittest -v dev/test_check_model_readiness.py
python3 dev/check-model-readiness.py \
  --corpus /secure/evaluation/target-corpus.json \
  --space target-space --output-dir /secure/evaluation/report \
  --token-file /run/secrets/readiness-token \
  --provider-billing /secure/evaluation/provider-billing.json \
  --require-target-gate
```

令牌只从权限受限文件读取，不写入命令行参数或报告；真实模型密钥仍只通过部署环境注入。当前仓库没有目标语料、真实账单和目标容量数据，P2 目标环境验收仍需外部输入。

### 工具与审批

注册时可省略或传 null 的字段有 `timeoutSeconds`（默认 30，范围 1–120）和 `maxResponseCharacters`（默认 120000，范围 1–1000000）。显式传 0、负数或越界值返回 HTTP 400。两个 Schema 字段均为 JSON 字符串。

```bash
curl -fsS http://localhost:8080/api/v1/apps/product-a/admin/tools \
  -H 'Content-Type: application/json' \
  -d '{"toolKey":"ticket-review","name":"Review","effect":"PROPOSAL","endpoint":"stub://echo","inputSchema":"{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"type\":\"object\"}","outputSchema":"{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"type\":\"object\"}"}'
```

在空库执行一次，确认返回 201 和上述默认值。重复注册会创建新版本。内部联调可用开发身份与离线桩验证接口、队列和审批恢复。上线前还需在目标环境验证 IdP 权限隔离、真实模型质量与成本、负载和故障恢复。

`READ_ONLY` 工具可以直接调用，`PROPOSAL` 工具只生成提案。平台拒绝登记 `WRITE` 工具。HTTPS 端点在登记和调用时都要通过 `PLATFORM_TOOL_ALLOWED_HOSTS` 校验，HTTP 客户端不跟随重定向。离线联调可使用 `stub://echo`。只读调用会校验输入输出 Schema，保存幂等回执，并检查租约代次及响应长度。

1. 持有 `tools.propose` 的调用方为指定工具版本创建提案。请求体包含 `target`、符合工具 Schema 的 `input` 和可选的 `ttlSeconds`，有效期默认 900 秒，范围为 1 到 86400 秒。同一主体在同一工具版本下重试需沿用幂等键，改变目标、参数或有效期会返回 `409 IDEMPOTENCY_CONFLICT`。
2. 创建人凭 `tools.read` 查看自己的提案。审批人需同时持有 `tools.read` 和 `tools.review`，可查询本应用的待审列表和详情。列表省略输入和摘要值。审批前应读取详情，核对工具版本、目标、完整参数和到期时间。
3. 决定请求只接受 `decision` 和详情中的 `requestHash`。同一审批人重复提交相同决定会取得原回执。修改决定、重复使用其他提案的摘要、审批过期或已停用工具的待审提案都会返回 409。

例如，假设已登记 `ticket-review` 第 1 版，效果为 `PROPOSAL`，输入 Schema 允许 `text` 字段。以下命令可在本地开发环境创建提案。

```bash
curl -sS http://localhost:8080/api/v1/apps/product-a/tools/ticket-review/versions/1/proposals \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: ticket-14-review-001' \
  -d '{"target":"ticket-14","input":{"text":"建议关闭已解决工单"},"ttlSeconds":900}'
```

向对应的 `/tools/proposals/{proposalId}/decisions` 发送 `{"decision":"APPROVED","requestHash":"<详情中的 64 位摘要>"}` 即可批准，拒绝使用 `REJECTED`。开发身份 `product-a` 同时拥有提交和审批权限。需要分人复核时，应通过 IdP 将这两组权限授予不同主体。**独立提案只记录决定。工作流提案获批后恢复指定步骤，两种提案都不会触发工具写入。**

### 固定工作流

工作流在注册时固定每一步的能力版本和绑定修订。子 Run 的入队、预算预留和步骤关联在同一事务中提交。接管任务的 Worker 可通过 `currentRunId` 和步骤幂等键继续执行。`stepResults` 返回已完成步骤的结果，`lastEventId` 可用于 SSE 续读。取消或到期时，工作流终态与子 Run 取消请求一起提交。排队中的子 Run 立即释放预算，执行中的子 Run 由 Worker 处理取消请求。

`workflows.read` 允许读取自己的运行与事件。跨主体读取还需要 `workflows.read.all`。取消自己的工作流需要 `workflows.run`，取消他人的工作流还需 `workflows.read.all` 和 `workflows.cancel.all`。当前不支持分支、并行和智能体节点。

#### 执行前人工审批

步骤可选填 `approval`。下面的配置让审批人核对即将送入文本生成的内容。须先注册同应用下的 `PROPOSAL` 工具，输入 Schema 需接受该步骤的完整输入。

```json
{
  "stepKey": "draft",
  "capabilityId": "text-generation",
  "capabilityVersion": 1,
  "inputTemplate": {"text": {"$from": "input.text"}},
  "approval": {"toolKey": "ticket-review", "toolVersion": 1, "target": "工单回复", "ttlSeconds": 300}
}
```

发布含审批步骤的工作流需要 `workflows.manage` 和 `tools.read`，启动需要 `workflows.run` 和 `tools.propose`。进入 `WAITING_APPROVAL` 时，`currentProposalId` 指向待审提案，详情中的 `workflowRunId` 和 `workflowStepKey` 标明来源。审批沿用上面的决定接口。等待期间释放 Worker 租约，暂不创建子 Run 或预留该步预算。审批和工作流截止时间以较早者为准。

批准会将原步骤重新排队。Worker 复核工具版本、参数和能力绑定后才提交子 Run。拒绝会以 `APPROVAL_REJECTED` 结束工作流，提案到期会以 `APPROVAL_EXPIRED` 超时，等待时停用审批工具会以 `APPROVAL_TOOL_DISABLED` 失败。取消后迟到的决定不会恢复工作流。SSE 会追加 `approval_requested`、`approval_granted` 或 `approval_rejected` 事件。

## 构建与验收

在 JDK 25 环境执行构建和 PostgreSQL 集成测试。

```bash
./mvnw clean verify
python3 -m unittest discover -s dev -p 'test_*.py'
python3 dev/check-openapi.py docs/openapi/platform-v1.json
```

集成测试使用 Testcontainers 启动隔离的 PostgreSQL 18.6 实例和非超级用户运行账号。测试覆盖双应用隔离、生成与结构化提取、检索问答与引用、JWT、租户与应用停用、个人撤权与恢复、SSE 断流、Run/工作流/评测 Worker 在线复核、预算与幂等、租约与恢复、审批和工作流恢复、模型重试与计费、生产配置守卫、V14 聚合函数与心跳、V15/V16 撤权同步、通用对象存储、异步入库任务租约与取消重试、文件扫描、解析子进程、seccomp/AppArmor、clamd、备份与 PITR 等路径。v0.3.0 基于的 RC2 候选代码 `e69e052` 在 JDK 25 与隔离 PostgreSQL 18.6 上通过 152 项 `clean verify`，零失败、零错误、零跳过；Python 契约测试 81 项通过。当前分支的验证结果见[工程进度](docs/progress.md)。统一证据与部署方自验矩阵见[RC2 开源发布候选与部署自验说明](docs/production-readiness/rc2-candidate.md)，各工作流补充证据见[身份与权限](docs/production-readiness/identity-access.md)、[模型质量](docs/production-readiness/model-quality.md)、[运维](docs/production-readiness/operations.md)、[稳定性](docs/production-readiness/stability.md)和[发布工程](docs/production-readiness/release-engineering.md)。

打包产物可以使用 JDK 25 运行 `./mvnw -DskipTests package`。完整验证使用 `./mvnw clean verify`，容器镜像由多阶段 Dockerfile 构建。Compose 默认让 API 进程只处理 HTTP，让 Worker 进程独立领取和执行数据库队列。需要临时合并运行时可设置 `PLATFORM_RUNTIME_WORKER_ENABLED=true`。

## 当前范围

- 已交付两个初始能力版本、两个应用、发布接口、应用绑定、激活与回滚、文本生成、结构化提取和字段级证据验证。
- 已交付同步与异步 Run、数据库队列、Worker 租约、SSE 续读、取消、幂等、输入输出 JSON Schema 验证和结果审计事件。
- 已交付租户、应用与能力绑定额度预留和结算、追加账本、迟到回执核对、PostgreSQL RLS 和分离的迁移账号。
- 已交付追加式个人访问决定、撤权与恢复审计、SSE 撤权断流，以及 Run、工作流和评测 Worker 在外部调用前的在线权限复核。目标 IdP 事件同步和目标环境传播时延仍待验收。
- 已交付应用隔离的版本化评测集、评测运行快照、独立评测 Worker、逐样本输出校验、加权得分、最低分发布资格判断和候选绑定 promote 门禁。
- 已交付应用隔离的知识空间、文件修订、增量切块、文档授权、混合检索、融合重排、引用问答与检索评测、删除后失效和索引切换并发保护。
- 已交付文件上传、原件 SHA-256 校验、可选 clamd 扫描，以及每文件独立子 JVM 或受限解析容器的同步解析隔离。
- R0 最小范围保留默认 PostgreSQL 的通用对象内容路径：同步上传写入 `platform_objects`/`platform_object_bytes` 并关联文档修订，下载校验完整性并兼容旧 `knowledge_file_objects`。
- R0 最小范围保留基于数据库租约的异步上传任务（`202`、状态查询、取消、重试和租约代次接管）、解析器 SPI 与公开 OpenAPI 3.1 快照/契约检查。
- 已交付版本化只读工具、HTTPS 主机白名单、输入输出 Schema 校验、幂等调用、响应上限和调用回执。
- 已交付独立的工具提案、待审列表、审批回执、过期与停用检查、一次性决定及审计。
- 已交付固定顺序工作流、能力版本与绑定修订固定、持久化步骤结果、租约恢复、截止时间扫描和取消接口。
- 模型执行当前由内建文本生成和结构化提取执行器处理。OpenAI 兼容、DeepSeek 和本机 Ollama 统一通过 Spring AI 接入。应用可绑定获准部署，并沿用 Run 游标恢复文本增量。详见[模型绑定与 Run 增量订阅](docs/model-streaming.md)。
- R1 将文本生成、结构化提取和抽取式知识问答接入版本化执行器注册表。新发布的单步计划在入库前编译和校验，历史版本保留原执行语义。见[契约、问答发布和首次绑定示例](docs/capability-kernel.md)。
- 已有版本还包含生产配置启动保护、Worker 心跳与任务队列聚合指标、42 条 Prometheus 规则、监控与发布回滚资料、加密定时备份与 WAL/PITR 恢复脚本、解析隔离与 clamd 演练、分档长稳驱动，以及 SBOM、漏洞扫描和本地摘要签名验证。这些成果保留为后续可复用资产。当前路线不继续把运维和发行能力作为主线，部署方使用生产环境时仍需独立完成目标环境验收。

通知投递、保留期清理、对象生命周期、S3 兼容与本机文件对象存储、模型/嵌入/IdP 事件源 SPI、Helm/Kustomize、正式签名发行流水线和官方多架构镜像仍不在 R0 最小版本中。生成式问答、OCR、历史文件重扫、外部审批凭据核验与写入工具、分支及并行工作流、受限智能体、应用管理界面和真实模型质量验收仍待后续阶段。评测保留精确匹配门禁，另行记录任务评分与人工复核。实际产品试用待开展，见[内部试用与任务评测](docs/internal-trial.md)。默认 `development` 身份只适用于本地验证。

产品能力优先级见[项目执行计划](docs/roadmap.md)，分阶段架构和目标环境验收要求见[架构与交付状态](docs/architecture.md)。

## 项目状态与参与

- 许可证为 [MIT](LICENSE)，版权署名为 Caspian。第三方组件分别遵循其自身许可证，清单与生成方式见[第三方开源组件声明](THIRD_PARTY_NOTICES.md)和[开源合规与依赖证明](docs/compliance/README.md)。
- 贡献方式、风险分级验证和提交要求见[参与贡献](CONTRIBUTING.md)。
- 安全问题请按[安全策略](SECURITY.md)私下报告，不要创建公开问题。
- 开发阶段摘要见[变更记录](CHANGELOG.md)，阶段证据和未验证范围见[工程进度](docs/progress.md)。
