# 身份、权限与在线撤权

本文记录 v0.3 身份与权限工作流（`codex/v0.3-idp-access`，基线 `main` 提交 `7a07d78`）的代码加固、隔离环境证据和生产准入边界。该分支关闭了仓库内可完成的个人撤权与 Worker 在线复核缺口。目标 IdP 联调、真实撤销事件传播和生产时钟/密钥/网络条件尚未验收，因此 P1 仍保持打开，正式生产发布结论仍为 **NO-GO**。

## 实现范围

### 令牌与请求入口

- JWT 必须包含 `iss`、`aud`、`exp`、`iat`、`tenant_id`、`app_id`、`sub`。
- `iat` 缺失、晚于平台时钟 60 秒以上或不早于 `exp` 的令牌一律返回 401。
- `tenant_id` 与 `app_id` 必须对应已启用租户和应用，路径中的应用必须与 `app_id` 一致。
- 每次业务请求在进入控制器前，在租户与应用的数据库范围内读取最新个人访问决定。
- 被撤权主体的请求返回 `403 SUBJECT_ACCESS_REVOKED`。恢复访问后，签发时间不晚于恢复决定的旧令牌返回 `403 SUBJECT_ACCESS_STALE`。
- Run 与工作流 SSE 循环持续复核令牌期限、租户/应用启用状态和个人撤权状态。失效时关闭连接，客户端使用新令牌和 `Last-Event-ID` 续读。

### 访问决定管理

| 方法 | 路径 | 所需权限 | 用途 |
|---|---|---|---|
| `GET` | `/api/v1/apps/{applicationId}/admin/access/subjects/{subjectId}` | `platform.access.manage` | 查询当前应用内的最新个人访问决定 |
| `PUT` | `/api/v1/apps/{applicationId}/admin/access/subjects/{subjectId}` | `platform.access.manage` | 追加撤权或恢复决定 |

请求体示例：

```json
{"blocked": true, "reason": "security incident"}
```

恢复时提交 `{"blocked": false, "reason": "restored after review"}`。主体标识不能为空、不能为通配符 `*`、不能包含控制字符或首尾空白，最长 256 个字符。原因最长 500 个字符。

每次变更在 `platform_subject_access_decisions` 追加一条决定，并写入 `platform_audit_events` 的 `SUBJECT_ACCESS_REVOKED` 或 `SUBJECT_ACCESS_RESTORED` 审计事件。数据库表启用并强制执行行级安全，运行账号仅具备 `SELECT` 与 `INSERT` 权限。表内 `source` 目前只由本地管理 API 写入 `API`，为后续 IdP 同步保留 `IDP` 值。

### Worker 在线复核

Worker 不保存用户令牌，使用任务记录中的原提交主体和任务创建时间访问数据库中的权威决定。

| 执行路径 | 复核时点 | 阻止后的行为 |
|---|---|---|
| Run | `markAttemptSubmitted` 记录外部模型尝试之前 | 抛出 `SUBJECT_ACCESS_REVOKED` 或 `SUBJECT_ACCESS_STALE`，Run 进入 `FAILED`，未提交的尝试标为 `INTERRUPTED`，释放预算预留 |
| 固定工作流 | 创建审批提案之前、提交子 Run 之前 | 以相同错误码结束工作流，不创建提案或子 Run，不新增预算预留 |
| 评测 | 每次模型调用的 `beforeProviderCall` 检查点 | 以相同错误码整体终止评测，不保存该样本通过结果 |
| 工具与审批 API | 每个 API 请求进入控制器之前 | 撤权主体不能查询、创建或决定提案，其他审批人不受影响 |

恢复决定只对恢复后新签发或新建的工作生效。撤权前创建、恢复后重启执行的 Run、工作流和评测会收到 `SUBJECT_ACCESS_STALE`。调用方需要重新认证并提交新工作。

## 验证证据

| 项目 | 记录 |
|---|---|
| 分支 | `codex/v0.3-idp-access` |
| 基线 | `main` 的 `7a07d78` |
| 业务代码提交 | `46496cc` |
| 环境 | JDK 25，Colima Docker，PostgreSQL 18.6 Testcontainers |
| 身份与权限专项 | `./mvnw -B -ntp -Dtest=JwtIsolationIntegrationTest test`，15 项通过，0 失败，0 错误，0 跳过 |
| 分支全量验证 | 在 `46496cc` 执行 `./mvnw -B -ntp clean verify`，84 项通过，0 失败，0 错误，0 跳过 |

专项中与 v0.3 直接相关的 6 项回归：

1. `personalRevocationBlocksApiClosesStreamsAndRestorationRequiresFreshToken` 验证管理权限、撤权后 API 403、SSE 断流、恢复后旧令牌 `SUBJECT_ACCESS_STALE`、等待新签发时间后的新令牌可用、审计动作顺序与排队 Run 清理。
2. `personalRevocationStopsQueuedWorkAndRestorationKeepsPreRestoreWorkStale` 验证已领取 Run 在模型调用前被阻断、尝试中断、预算释放、恢复后撤权前任务保持陈旧、新签发令牌可提交并完成新 Run。
3. `revokedApproverCannotDecideAndAnotherReviewerRemainsOperational` 验证被撤权审批人不能提交决定，另一审批人仍可正常审批。
4. `subjectAccessDecisionsRemainScopedToTenantAndApplication` 验证同一主体在同一租户不同应用及不同租户同名应用之间互不影响。
5. `workerRechecksPersonalAccessBeforeWorkflowAdmissionAndApprovalCreation` 验证工作流创建审批提案和提交子 Run 两个入口均在撤权后阻断。
6. `workerRechecksPersonalAccessBeforeEvaluationProviderCalls` 验证评测 Worker 在模型调用检查点终止评测且不保存样本结果。

既有专项继续覆盖：签名与发行方校验、缺失或非法受众、过期时间、缺失/超前/倒置 `iat`、公钥轮换后的旧密钥拒绝、租户与应用停用传播、令牌过期断流与持久任务隔离、知识文档 ACL、审批作用域隔离和 CORS 白名单。全量验证同时覆盖知识服务、工具、工作流、评测、预算、租约、解析隔离和扫描回归。

## 生产准入边界

以下条件无法由仓库内测试替代，必须在目标环境取得真实记录后才能关闭 P1。

### 目标 IdP 输入

- 目标 IdP 的 OIDC 发行方、发现文档地址、签名算法、密钥轮换机制与平台受众值。
- 真实令牌声明映射。确认 `tenant_id`、`app_id`、`sub`、`scope` 或 `platform_scopes` 与平台约定一致。
- 访问令牌有效期、刷新令牌行为、`iat` 精度、平台与 IdP 的时钟同步情况。
- 目标 IdP 或上游 HR/SCIM/安全系统的个人撤权事件来源，以及事件到平台管理 API 的适配方式。
- 可测试的租户、应用、普通用户、审批人和管理员身份。

当前分支只提供本地个人访问决定管理和 API。IdP 的 SCIM、Webhook、事件队列连接器尚未实现，目标 IdP 的个人撤权传播链路尚未验收。

### 待执行目标环境场景

| 场景 | 目标证据 | 当前状态 |
|---|---|---|
| 令牌签名与声明 | 目标 IdP 实际令牌经 OIDC 发现与 JWKS 验签后访问成功，错误受众、错误应用和缺少声明被拒绝 | 待目标 IdP |
| 密钥轮换 | 在真实缓存策略下完成密钥重叠、切换和旧密钥退役，记录旧密钥最终失效时间 | 待目标 IdP |
| 令牌过期与刷新 | 记录过期前、过期后和刷新后的 API/SSE 行为 | 本地临时密钥覆盖，待目标 IdP |
| 租户与应用停用 | 停用后新请求被拒绝，SSE 断流，排队任务在外部调用前失败 | 本地隔离数据库覆盖 |
| 个人撤权传播 | 从权威撤权信号到后续 API 阻断、SSE 断流和 Worker 检查点阻断的真实时延与审计记录 | 本地管理 API 与 Worker 检查已覆盖，真实上游信号待验收 |
| 恢复与旧凭据 | 恢复后旧令牌、旧执行上下文和撤权前任务均被拒绝，新认证可继续 | 本地隔离数据库覆盖 |
| 审批隔离 | 被撤权审批人无法读取或决定提案，其他审批人正常，跨应用审批隔离 | 本地隔离数据库覆盖 |
| 可观测与值班 | 撤权阻断、陈旧令牌、IdP 验签失败和 JWKS 刷新失败具备日志、指标与告警路由 | 尚未接入目标监控 |

### 技术边界与运行要求

- 权限检查是外部调用前的数据库检查点。已经发出的模型、工具或外部请求无法撤回，只能阻断下一检查点或后续步骤。
- 恢复判断依赖 IdP 与平台时钟。若 IdP 时钟落后于平台，新签发令牌可能在一段时间内被判定为 `SUBJECT_ACCESS_STALE`。生产环境必须配置可靠时间同步，并保留安全侧拒绝行为。
- JWT 公钥缓存、IdP 暂时不可用时的拒绝策略、网络分区与重试行为需要在目标部署拓扑中测量。
- 个人撤权阻止该主体继续使用平台。它不删除该主体历史创建的知识文档、评测集或其他持久数据，删除与留存按各资源策略单独执行。
- 决定表为追加记录。长期保留、归档和审计导出策略需结合目标合规要求确定。
- 现有全量验证使用合成身份、临时 OIDC 服务和测试数据库，不包含任何真实 IdP 或生产凭据。

## 下一步

1. 提供目标 IdP 参数与测试身份，确定个人撤权事件从权威系统进入平台的协议和信任边界。
2. 在目标环境完成上表全部场景，保存请求、审计、指标、时延与告警触发记录。
3. 由身份与安全负责人评审个人撤权时延、失败策略、时钟同步和审计留存，确认是否满足生产 SLO。
4. 将目标环境证据绑定到最终候选提交与镜像摘要。最终候选需重新执行全量 `clean verify` 与隔离演练。
5. 只有 P1 至 P8 全部关闭并获得明确发布授权后，才发布正式生产版本。
