# RC2 IdP 撤权事件同步

`codex/v0.3-idp-sync` 在 RC1 候选基线上增加至少一种受控个人撤权连接器：签名 Webhook。它复用 V15 追加式访问决定和 Worker 在线复核路径，并以 V16 扩展事件幂等、顺序和接收时间元数据。目标 IdP 的真实协议确认、测试身份、传播时延和密钥托管仍属于 P1 目标验收，未由本地回归替代。

## 连接器契约

启用方式：

- `PLATFORM_IDP_SYNC_ENABLED=true`
- `PLATFORM_IDP_SYNC_ACTIVE_KEY_ID` 与 `PLATFORM_IDP_SYNC_ACTIVE_SECRET`（密钥至少 32 个字符）
- 可选 `PLATFORM_IDP_SYNC_PREVIOUS_KEY_ID` 与 `PLATFORM_IDP_SYNC_PREVIOUS_SECRET`，两者必须同时配置且密钥标识不能与当前密钥相同，用于零停机轮换
- `PLATFORM_IDP_SYNC_MAXIMUM_CLOCK_SKEW` 默认 `PT5M`，`PLATFORM_IDP_SYNC_MAXIMUM_EVENT_AGE` 默认 `PT24H`，`PLATFORM_IDP_SYNC_MAXIMUM_BODY_BYTES` 默认 65536

真实密钥只通过受控运行环境注入，不写入代码、Compose 默认值、日志、测试报告或本文档。

请求路径为 `POST /api/v1/integrations/idp/revocation-events`。该路径在 JWT 模式下不要求业务 Bearer 令牌，但控制器在写入前强制校验来源签名；连接器关闭时返回 404。

请求头：

| 请求头 | 约束 |
|---|---|
| `X-IdP-Key-Id` | 必须匹配当前或上一轮已配置密钥标识 |
| `X-IdP-Timestamp` | Unix 秒级时间戳，与平台时钟偏差不得超过配置窗口 |
| `X-IdP-Event-Id` | 非空、去除首尾空白后与请求体 `eventId` 完全一致，最长 256 字符 |
| `X-IdP-Signature` | `v1=<64 位小写十六进制 HMAC-SHA256>` |

待签名规范串为：

```text
<X-IdP-Timestamp>\n<X-IdP-Event-Id>\n<请求体原始字节的 SHA-256 小写十六进制>
```

使用对应密钥的 UTF-8 字节计算 HMAC-SHA256。比较采用常量时间。密钥或签名缺失、错误、时间戳超出窗口均返回 401；时间戳超出窗口后，即使事件内容与之前相同也会被拒绝，从而限制签名重放。

请求体示例：

```json
{
  "eventId": "idp-event-2026-0001",
  "action": "REVOKE",
  "tenantId": "target-tenant",
  "applicationId": "product-a",
  "subjectId": "alice",
  "occurredAt": "2026-12-22T03:00:00Z",
  "sequence": 42,
  "reason": "security incident"
}
```

- `action` 仅允许 `REVOKE` 或 `RESTORE`。
- `tenantId`、`applicationId`、`subjectId` 使用与本地访问决定相同的标识约束；目标应用必须已注册。
- `occurredAt` 是权威事件发生时间，不得晚于平台时钟加允许偏差，也不得早于 `maximumEventAge` 保留窗口。
- `sequence` 为来源的非负整数，用于同一主体、同一发生时间下的确定性排序。
- `reason` 最长 500 字符并使用与本地决定相同的原因规范化。

## 幂等、乱序、重放与失败重试

一次成功处理在同一数据库事务内完成决定插入与 `platform_audit_events` 追加。事务失败不会留下部分决定或审计，上游可使用同一事件标识重试。签名时间窗内的重试与重复投递返回 200，响应标记 `duplicate=true`、`applied=false`。

V16 为 `platform_subject_access_decisions` 增加 `event_id`、`source_sequence`、`event_fingerprint`、`received_at`，建立 `(tenant_id, application_id, event_id)` 唯一部分索引，并要求外部事件只能来自 `IDP`。同一个事件标识再次提交但内容或动作变化时返回 409 `IDP_EVENT_CONFLICT`。内容指纹按动作、租户、应用、主体、发生时间、序号与规范化原因计算。

读取最新决定时按 `changed_at DESC, source_sequence DESC NULLS LAST, decision_id DESC` 排序。较新的决定先到、较旧事件后到时，旧事件仍追加保存供审计，但响应 `applied=false`、`outOfOrder=true`，返回状态保持为较新的决定。若上游存在序号但发生时间相同，则较大序号优先。事件发生时间按 UTC 持久化，并作为恢复后陈旧凭据和旧任务的判定基准。

指标观测：

- `platform_idp_revocation_events_total{result,action|reason}`：低基数计数，结果限定为 `applied`、`duplicate`、`out_of_order`、`rejected`，拒绝原因限定为固定规则类别。
- `platform_idp_revocation_propagation_seconds`：事件发生时间至合法接收处理的传播时延，带固定 `result` 与 `action` 标签，不包含租户、主体、事件标识、原因内容或请求体。

## 回归证据

被测实现提交为 `aaef13061085`。

| 项目 | 结果 |
|---|---|
| 全量命令 | `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-25.jdk/Contents/Home TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock ./mvnw -B -ntp clean verify` |
| 全量测试 | 151 项通过，0 失败、0 错误、0 跳过 |
| 针对性测试 | `IdpSyncPropertiesTest` 3 项与 `JwtIsolationIntegrationTest` 18 项，合计 21 项通过 |
| 数据路径 | PostgreSQL 18.6、Flyway V1 至 V16、强制 RLS 与运行角色最小权限 |

专项验证覆盖：

- 恒定时间 HMAC、活动与上一轮密钥、错误密钥、过期时间戳和超过事件年龄窗口的失败关闭。
- 重复事件幂等、同标识内容冲突、乱序旧事件保留审计但不覆盖新状态、相同发生时间序号排序，以及决定与审计同事务。
- 撤权事件后 API 返回 `403 SUBJECT_ACCESS_REVOKED`、SSE 断流、已领取 Run 在外部模型调用前终止并标记 `INTERRUPTED`。
- 恢复事件后旧令牌返回 `403 SUBJECT_ACCESS_STALE`，撤权前排队任务在恢复后执行仍以 `SUBJECT_ACCESS_STALE` 失败；延迟 1 秒后的新令牌可提交新任务。
- 响应、日志和指标不包含签名密钥、请求体正文或查询内容。

## P1 目标环境仍需完成

1. 目标 IdP 确认采用本 Webhook 契约，或另行提供受支持的适配字段；由 IdP 侧完成事件签名与重试。
2. 在目标环境注入活动密钥并演练上一轮密钥轮换、时钟偏差、失败重试和密钥退役。
3. 记录事件发生、签名到达、V16 写入、首次 API 拒绝、SSE 关闭、Worker 下次外部调用阻断的真实时延与审计编号，绑定 RC2 提交、镜像摘要和负责人。
4. 完成目标租户/应用/审批人/密钥轮换、监控路由和值班响应验收后，才可关闭 P1。仅有本地模拟 IdP 结果不能标记为生产能力证据。
