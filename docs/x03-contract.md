# X03 · 命名部署接入契约

1. 在 `platform.routing.deployments.<id>` 增加 `provider=vllm`，只接受带显式端口的回环 HTTP(S) 地址和 `/v1` 路径，模型名为非空、无空白的服务端标识。沿用授权、禁用、本地限制和生产 HTTPS、凭据与正费率校验，HTTP 不可携带密钥。只配置可信且不重定向的本地服务，部署方须限制进程出站网络。
2. 使用现有 Spring AI OpenAI Chat Completions 客户端与严格 JSON Schema、流式用量协议。绑定以 `@id` 选择部署，同提供方可配置 `@id|@backup`。全局模式与原 OpenAI、DeepSeek、Ollama 入口不变。服务端必须支持这些请求选项，实际模型兼容性由部署方自验。
3. 复用 V21 调度快照、Run 尝试、评测结果、预算流水和审计，以 Run ID 关联历史。未配置价格时按 costStatus=UNKNOWN 展示，账本数值不可当作供应商账单。无数据库或公开 API 结构变化，V1–V24 保持原样。

复演和边界见 [X03 验收](phase4/x03/README.md)。
