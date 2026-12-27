# P04/F06 管理看板只读接口 v1

`GET /api/v1/apps/{applicationId}/admin/dashboard?from=2026-12-25&to=2026-12-25&targetApplicationId=product-b`

路径是管理上下文，始终与 JWT app_id 一致。仅已认证且有效的租户、应用与主体可用。沿用 P02 同租户目录范围（含已停用应用的历史），要求 `platform.applications.read` 或 `platform.applications.manage`，另需显式 `platform.dashboard.read` 查看用量及费用。开发桩也需显式配置权限。applicationIds 为可选目标的完整 ID 列表，按 ID 升序。省略 targetApplicationId 查全部授权应用。禁止传租户。from、to 必填，UTC 公历 YYYY-MM-DD，首尾均含，1–93 日。拒绝重复、多余和空参数。

200 合成样例，所有字段始终存在。去掉 targetApplicationId 时响应中该字段为 null。

```json
{
  "from":"2026-12-25","to":"2026-12-25","targetApplicationId":"product-b",
  "applicationIds":["product-a","product-b"],
  "totals":{
    "calls":3,"terminal":2,"succeeded":1,"successRate":0.5,
    "confirmed":{"runs":1,"inputTokens":20,"outputTokens":5},
    "estimated":{"runs":1,"inputTokens":10,"outputTokens":0},
    "unknownTokenRuns":1,
    "costs":[
      {"currency":"CNY","estimatedMicrounits":null,"settledMicrounits":null,"unknownRuns":1},
      {"currency":"USD","estimatedMicrounits":"120","settledMicrounits":"120","unknownRuns":0}
    ]
  },
  "daily":[
    {"date":"2026-12-25","calls":3,"terminal":2,"succeeded":1,"successRate":0.5,
     "confirmed":{"runs":1,"inputTokens":20,"outputTokens":5},
     "estimated":{"runs":1,"inputTokens":10,"outputTokens":0},"unknownTokenRuns":1,
     "costs":[
       {"currency":"CNY","estimatedMicrounits":null,"settledMicrounits":null,"unknownRuns":1},
       {"currency":"USD","estimatedMicrounits":"120","settledMicrounits":"120","unknownRuns":0}
     ]}
  ],
  "dispatches":3,"retryAttempts":1,"attributedCalls":2,"runsWithoutSnapshot":1,
  "models":[{"model":"alpha","calls":1,"dispatches":2,"share":0.5},{"model":"beta","calls":1,"dispatches":1,"share":0.5}]
}
```

- calls 按创建日计全部已受理 ai_runs，一 Run 一次。幂等重放、租约接管、内部重试与回退不增次数。新 Run 另计。排除受理前拒绝、独立评测和工作流父记录。terminal 包括 SUCCEEDED、FAILED、CANCELLED、TIMED_OUT，排队和执行中排除在分母外。successRate = succeeded / terminal，分母零为 null。比率为 0–1，四舍五入至六位。
- 按主计划 §4，模型占比按逻辑调用计算。每个 Run 只归属到 R3 model_calls 最后一次分派的配置模型名 modelVersion，同名合并。回退到另一模型时只归属最后承接的模型。models 仅列至少归属一次的模型，按 calls 降序、同量按模型名升序。share = 该模型 calls / 全部已归属的 attributedCalls。无归属时 models 为空。缺名、无快照均从分母排除，未归属数 = totals.calls − attributedCalls。runsWithoutSnapshot 只计无快照（含旧记录、未分派与非模型 Run），不从当前绑定推断。
- dispatches 为快照中全部分派尝试次数。retryAttempts 为各 Run 首次之后的分派次数之和，含回退。模型行内 dispatches 计该模型全部尝试，含后来回退到其他模型的尝试。只参与早期尝试、从未最终承接的模型及缺名分派只计入整体尝试总数。示例中一条 Run 从 alpha 回退至 beta，另一条只分派给 alpha，第三条尚未分派。
- Token 按 Run 用量回执汇总一次，重试不倍乘，未获回执的额外消耗无法推算。confirmed 与 estimated 由回执 estimated 区分。无有效回执、待核对计入 unknownTokenRuns。组内 runs=0 时两个 Token 字段均为 null，有记录的零为数字 0。
- costs 按预算币种升序，不换算、不跨币种加总。金额为十进制整数字符串，单位为百万分之一币种单位。estimatedMicrounits 为有定价回执的费率估算，settledMicrounits 为其中已写入 SETTLEMENT 的内部账本金额。两者重叠，不能相加，均不代表供应商最终账单。预留、释放和待核对项不计结算。缺定价或缺用量记 unknownRuns，已知部分照常显示并标记不完整。没有已知金额为 null，明确零为 "0"。迟到回执按原 Run 创建日更新。
- daily 按日期升序补齐，空日示例见下。totals 结构相同，去掉 date。无数据时 applicationIds 仍返回授权范围，dispatches、retryAttempts、attributedCalls 与 runsWithoutSnapshot 为 0，models 为空。

```json
{"date":"2026-12-26","calls":0,"terminal":0,"succeeded":0,"successRate":null,
 "confirmed":{"runs":0,"inputTokens":null,"outputTokens":null},
 "estimated":{"runs":0,"inputTokens":null,"outputTokens":null},"unknownTokenRuns":0,"costs":[]}
```

400 参数错误，401 需认证，403 身份或权限不足，404 目标不存在或跨租户。错误时清除旧数据，禁止用近期列表估算全量。仅返回上述聚合与目录 ID。

## 联调边界

已承接 P02/P03 目录与绑定查询。历史分派无快照时不按当前绑定补齐，接口不提供部署引用、授权清单、提供方请求 ID、提示词、输入输出或操作人。本地看板可用 dev/f06.py --archive 查看合成历史。

使用 JDK 25、PostgreSQL 16 命令行工具、Python 3 和 cryptography。离线打包后运行隔离 HTTP 回归，或加 `--serve` 启动开发桩。临时数据库仅监听回环 15496，API 为 `http://127.0.0.1:18096`。前端可代理 /api，管理应用 product-a，按本文开头示例复演。Ctrl+C 退出并清理临时库。

```sh
export JAVA_HOME="$(/usr/libexec/java_home -v 25)"
export PATH="$JAVA_HOME/bin:/opt/homebrew/opt/postgresql@16/bin:$PATH"
./mvnw -o -B -ntp -DskipTests package
python3 dev/check-dashboard.py
python3 dev/check-dashboard.py --serve
```
