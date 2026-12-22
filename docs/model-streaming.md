# 模型绑定与 Run 增量订阅

## 选择部署

API 和 Worker 使用同一份部署登记与费率。保留 `platform.model` 的默认模式、模型白名单、重试和并发设置。普通模型名沿用旧路径。具名部署使用独立的提供方、端点、模型与授权，无需切换进程的全局模式。部署标识应保持稳定，更换端点或模型时使用新标识和新绑定修订，以便解释历史回执。

以下开发配置让两个应用访问同一台本地 Ollama 的两种协议。请按实际安装的模型替换名称。

```yaml
platform:
  routing:
    local-only: [local-development-tenant/product-a]
    deployments:
      native:
        provider: ollama
        url: http://127.0.0.1:11434
        model: qwen3.5:9b-mlx
        grants: [local-development-tenant/product-a]
      compat:
        provider: openai
        url: http://127.0.0.1:11434/v1
        model: qwen3.5:9b-mlx
        grants: [local-development-tenant/product-b]
  billing:
    model-rates: "@native=0/0;@compat=0/0"
```

在原有激活或候选绑定请求中，将 A 的 `textModel` 设为 `@native`，B 设为 `@compat`。提取使用 `extractionModel`。单个字段也可填 `@native|@spare`，前提是另行登记同提供方的备用部署并授权该租户与应用。无跨供应方自动切换。部署授权按完整的 `tenant/application` 匹配。禁用项用 `disabled: true` 表示。发布、提升候选和回滚都会检查具名引用。网关在执行时复核，限制并发、时限和预算。单部署耗尽可重试机会后短暂停用两秒。并发槽和冷却状态在进程内共享。

远程部署使用 HTTPS，通过外部配置注入 `api-key`，生产云模型还需正费率。费率按部署引用计，每百万输入和输出 token 分别指定计费微单位数。DeepSeek 使用 `provider: deepseek` 和 `https://api.deepseek.com`。本地 Ollama 仅允许回环地址。仅限本地的策略依赖受信任的本机服务，部署方需确保服务本身不会转发到云端。

## 消费连续文本

1. 通过原有 Run 创建接口提交 `mode: ASYNC` 和幂等键。订阅 `GET /api/v1/apps/{applicationId}/runs/{runId}/events`，接受 `text/event-stream`。同步等待也使用同一个 Run。
2. 按 SSE 的 `id` 处理所有持久事件，包括进度与终态。收到 `event: delta` 时追加 JSON 的 `text`。把已消费序号与本地展示状态一起保存，重连任一 API 时发送 `Last-Event-ID`，仅处理更大的序号。最终以 `snapshot` 或 Run 查询的校验结果为准，快照不追加到文本。结构化提取、抽取式问答与离线桩保留进度事件。
3. 默认断线只结束订阅，Worker 继续执行。主动取消使用 `DELETE /api/v1/apps/{applicationId}/runs/{runId}`。若希望客户端离开就停止生成，订阅时加 `?cancelOnDisconnect=true`，需 `runs.create` 权限。该订阅断开或超时会请求取消整个 Run，也会影响其他观察者。连接超时为五分钟。权限失效会停止推送。
4. 首个增量立即落库。之后按 128 个 UTF-16 单元或约 80 毫秒合并，检查点和最终回执也会刷新。每段最多 1024 个单元。模型侧缓冲 64 帧，溢出终止调用。SSE 分页读库，慢订阅者可按已处理游标重新连接，无需重启推理。产生增量的 Run 完成后按 `platform.runtime.event-retention` 保留续读窗口，默认七天。收到 `410 EVENT_CURSOR_EXPIRED` 后查询 Run 快照。窗口控制读取，不执行物理删除。
5. 首段前可在预算与剩余时限内重试或使用候选。每次写入复核租约、代次与访问权。持久化增量后不重放模型调用。中断时检查 `outcome=INTERRUPTED`、`errorCode=STREAM_INTERRUPTED` 和 `lastDeltaEventId`，状态区分失败、取消和到期。保留已提交片段，不把残稿当作成功输出。缺回执的已提交调用保留预留金额，进入 UNKNOWN 核对。迟到用量沿用既有按尝试结算路径，重复回执不重复扣费。

## 适配与复验

平台类型见 `PlatformModel`。三个提供方均由 Spring AI 处理请求与响应，没有保留直连协议实现。OpenAI 兼容接口请求流式用量与严格 JSON Schema。DeepSeek 关闭思考，提取使用 JSON Object 与提示词中的 Schema。Ollama 关闭思考并传递 numPredict 与 format。网关统管重试，适配层负责在取消时关闭对应 HTTP 调用。V20 仅为 Run 添加可空的最后增量游标，历史事件不需重排。

常规 `./mvnw clean verify` 包含三个提供方的本机协议测试。真实测试另行显式运行，需 JDK 25、可供 Testcontainers 使用的 Docker、本机 11434 端口及上述模型。

```sh
./mvnw -B -ntp -Dtest=LocalModelIT,RealStreamIT test
```

测试只发送合成输入。两个独立 Spring 上下文在同一 JVM 启动各自的 HTTP 服务与 Worker，共享隔离 PostgreSQL。测试转发器观察连接关闭，并可扣留真实末帧用于核对。测试费率只验证账本，未接入云账单。
