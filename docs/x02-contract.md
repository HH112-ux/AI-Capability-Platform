# X02 · 合成 WAV 离线分段（工作项 52）

选择音频。固定采样率使样本偏移与毫秒一一对应，离线桩可准确复演静音和信号边界。复用 V17 对象、知识文档与版本链接、V19 执行计划和 Run 账本，数据库保持 V24，无新增迁移或 X01 顺序依赖。

## 使用流程

路径均相对 `/api/v1/apps/{applicationId}`。使用已有知识空间。仅在本地隔离环境使用合成样本，模型模式为 stub，存储为 PostgreSQL，嵌入关闭，扫描遵循既有配置。

1. 管理员以 `platform.catalog.manage` 调用 `POST /admin/capabilities/releases`，kind 为 `AUDIO_SEGMENTS`，executionPlan 为 `{"executor":"audio-segments","executorVersion":1}`。inputSchema、outputSchema 传入 [输入](../src/main/resources/contracts/audio-segments-input.json)和[输出](../src/main/resources/contracts/audio-segments-output.json)的原始 JSON 字符串。再按返回版本调用现有应用绑定 activate。默认不发布、不自动授权。可执行请求见 [publish()](../dev/x02.py)。
2. 以 `knowledge.manage` 和 `knowledge.read` 调用 `POST /admin/knowledge/{spaceKey}/audio`，multipart 字段 `file`。201 返回 AudioSample。系统生成 `wav-{objectId}` 作为 sourceKey，事务内写入通用对象、知识文档、当前版本链接和登记审计。文档正文只写固定占位文本，分段结果只进入 Run。初始 ACL 仅上传者。
3. `GET /audio/{objectId}` 返回 objectId、documentId、spaceKey、sourceKey、revision、filename、mediaType、sha256、bytes、durationMs、committedAt、retention。凭 `knowledge.read` 及有效 ACL 可通过 `GET /knowledge/{spaceKey}/documents/{documentId}/file` 取回原件验证 SHA-256。
4. 以 `runs.create`、`runs.read` 和 `knowledge.read` 调用 `POST /capabilities/audio-segments/versions/{version}/runs`，带 Idempotency-Key。只接受对象 UUID，不接受文件地址、任意路径或内联字节。支持 SYNC 和 ASYNC。示例请求如下。

```json
{"input":{"objectId":"ebbcb4cc-753b-46c0-aa49-06a294695ed1"},"mode":"ASYNC"}
```

5. 以返回的 runId 查询 `GET /runs/{runId}`。成功时 outcome 为 COMPLETE。output 含 objectId、sha256、durationMs、simulatedMicrounits 与 segments。每 1000 毫秒一段，尾段取实际长度。每段的 [startMs, endMs) 映射为原件字节区间 [44 + 16 × startMs, 44 + 16 × endMs)。peak 为有符号采样绝对值最大值，零为 SILENCE，其余为 SIGNAL。仅做确定性信号识别，不做转写或语义推断。

## 校验与失败

| HTTP | code | 规则 |
| --- | --- | --- |
| 415 | UNSUPPORTED_AUDIO | MIME 必须为 audio/wav，文件名主体为 1–120 位 ASCII 字母、数字、连字符或下划线，首位为字母或数字，扩展名 .wav，大小写不敏感 |
| 413 | AUDIO_TOO_LARGE | 应用限定最多 480044 字节，最多读取上限加一字节。超过网关或容器 multipart 上限时可能先被上游拒绝 |
| 400 | INVALID_WAV | 严格 RIFF/WAVE，44 字节固定头、fmt 长度 16、PCM 1、小端 16 位、单声道 8000 Hz、每秒 16000 字节、块长 2、唯一紧随的 data 块。核对两个长度，无附加块或尾随数据，1–30000 个完整毫秒 |
| 422 | INVALID_INPUT | Run 输入不符合发布的 JSON Schema |
| 404 | KNOWLEDGE_FILE_NOT_FOUND | 未授权、删除、版本过期或不存在的样本统一不可见 |
| 403 | SUBJECT_ACCESS_REVOKED | 主体已停用。缺作用域也由既有权限层拒绝 |

上传经现有文件扫描策略检查。Worker 在分派前通过 ObjectStorageService 复核长度及摘要，损坏时 Run 失败，错误码 OBJECT_INTEGRITY，无分段输出。识别完成后验证输出 Schema 并再次检查样本可见性。

## 权限、留存与计量

- 沿用 JWT、租户及应用 RLS、任务所有者和知识 ACL。管理端使用 `PUT /admin/knowledge/{spaceKey}/documents/{documentId}/acl` 指定 applicationWide 和 readers。每次读 Run 由 authorizeRead 核对当前文档、对象提交状态、版本链接、摘要和读者权限，包含详情、列表、SSE 与幂等重放。撤权后详情等拒绝，列表过滤。重新授权可读仍有效的版本。
- `DELETE /admin/knowledge/{spaceKey}/documents/{sourceKey}` 逻辑删除，旧版结果和原件随即不可读。同键重建不复活旧版本。retention 为 NO_AUTOMATIC_PURGE，表示对象没有自动清除期。原始字节、修订、历史 Run 和账本仍可在数据库中保留。此范围不提供物理擦除、备份清理或已下载副本回收。
- 沿用 MODEL 计划的预算预留、尝试和结算，绑定的 local-deterministic 用于满足既有绑定校验。实际资源固定为 pcm-peak-v1，provider 为 offline，无外部推理。每段模拟 1 微单位，输入输出 token 均为 0，estimated 为 true，pricingConfigured 为 false，Run 的 usage.costStatus 为 UNKNOWN。实际费用未知，模拟金额参与本地预算。不要使用真实预算或账单。可用 objectId 对照 AUDIO_REGISTERED、以 Run 输入关联 runId，再核对 RUN_ACCEPTED、RUN_COMPLETED 与 platform_budget_ledger。
