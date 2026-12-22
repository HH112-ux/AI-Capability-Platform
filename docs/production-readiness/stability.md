# 稳定性、分档负载与 SLO 证据

本地演练使用合成数据、短生命周期的独立 Compose 项目、PostgreSQL 18.6、一个 API、两个 Worker、隔离解析器和 Worker 本地的 Ollama 协议模拟服务。向量为本地测试桩。Docker 必须预载指定应用镜像、postgres:18.6 和 python:3.12-slim。应用镜像需含完整 Git 提交的 OCI revision 标签。使用支持 !override 和 !reset 的 Compose 版本。报告始终标记 `classification: local_synthetic` 与 `productionReleaseAuthorized: false`。

```bash
python3 -B -m unittest dev/test_check_stability.py
python3 -B dev/check-stability.py --image "$CANDIDATE_IMAGE" --seconds 60 --clients 4 --output-dir "$NEW_REPORT_DIRECTORY"

# 多档负载：每档 clients:seconds，最多 12 档且总时长不超过 7 天
python3 -B dev/check-stability.py --image "$CANDIDATE_IMAGE" \
  --stages "4:300,8:600,16:900" --metric-interval 5 --resource-interval 5 \
  --environment-label "target-staging-01" --output-dir "$NEW_REPORT_DIRECTORY"
```

指定空目录保存 stability.json 和 stability.md。报告附带被测镜像 ID、架构、源码提交、驱动脚本 SHA-256、开始与结束 UTC 时间、阶段计划、各档独立测量和虚拟机资源配置。脚本不读取本地 .env，生成临时数据库口令，API 仅绑定随机回环端口。故障注入只使用本轮新建服务的容器 ID。退出时删除模拟服务、临时栈及卷，并核对资源清理结果。失败时检查 phase、failure 和 cleanedUp，若清理失败，按 cleanupProject 精确检查遗留的项目资源。

## 分档负载与恢复时间

`--stages` 按给定顺序逐档驱动，每档使用独立的 Run 客户端数量与持续秒数，`--clients` 与 `--seconds` 只在未提供 `--stages` 时生效。单档并发限制为 1 至 16，持续 5 秒至 24 小时，阶段数最多 12。每档分别统计 `catalog`、`accept`、`completion`、`endToEnd`、`upload`、`search`、`answer` 的请求数、错误率、成功吞吐、延迟分布和资源采样，结果保存在报告顶层 `stages` 数组，不并入总负载的分母。任一阶段出现空流量或错误率非零时演练直接失败。

顶层 `load` 为全部阶段累计及排空时间后的总体结果，顶层 `recovery` 固定记录六条恢复路径的实测毫秒数：`parserRestartToSearchMs`、`poolUnlockToSuccessMs`、`databaseRestartToReadMs`、`databaseRestartToRunMs`、`takeoverExpiryToStartMs`、`takeoverKillToSuccessMs`。`--metric-interval` 与 `--resource-interval` 控制 API 指标和 docker stats 的采样间隔；采样包含采集耗时，最大值可能错过瞬时峰值。

## 目标 Prometheus 快照

`--prometheus-url`、`--prometheus-token-file`、`--prometheus-job` 与 `--prometheus-interval` 启用目标 Prometheus 采集，使用 Prometheus HTTP API 以固定白名单查询周期性记录业务 HTTP 速率与 5xx 速率、HTTP/模型/解析/扫描 P95 记录规则、Hikari 活动与等待连接、Run 积压、最老任务年龄、活跃 Run Worker 和解析可用槽位。查询结果按 UTC `observedAt` 写入报告顶层 `prometheusSnapshots.values`，并附带来源、job、间隔、样本数、失败批次与查询列表。

安全与失败边界：

- 仅接受 `https` 基地址或 `127.0.0.1` 的回环 `http` 地址；拒绝 URL 中嵌入的用户名、口令、查询串、片段和非根路径。
- 令牌只从所有者私有、常规、非符号链接的文件读取，文件不得包含空白，大小上限 16 KiB；令牌不写入命令行参数、报告、标准输出或错误信息。
- HTTP 客户端绕过环境代理并禁止重定向；单次查询 10 秒超时、响应上限 1 MiB，只接受 `vector` 类型结果，`NaN` 记为缺失，无穷值视为失败。
- 查询失败时该字段记为 `null` 并计入 `queryErrorBatches`，不会伪造为 0。SLO 策略可要求快照样本与时间戳完整，缺失时放行门禁失败关闭。

## SLO 报告生成

`dev/report-soak-slo.py` 将一次稳定性报告和显式策略文件转换为可复核的 SLO 门禁报告：

```bash
python3 -B dev/report-soak-slo.py \
  --report "$REPORT_DIRECTORY/stability.json" \
  --policy dev/fixtures/soak-slo-policy.example.json \
  --output-dir "$NEW_SLO_DIRECTORY" \
  --owner "值班负责人" --reviewer "复核人"
```

输出目录必须是新目录，包含 `slo-report.json` 与 `slo-report.md`，记录原始报告和策略文件的 SHA-256、每项阈值与分母的实测值、规则和结果，以及阻断项。策略样例位于 `dev/fixtures/soak-slo-policy.example.json`，用于演示字段结构；目标策略中的阈值、阶段数、元数据与分母必须由目标负责人按批准容量重新确定。

失败关闭规则：

- 策略必须声明 `schemaVersion: 1` 和 `local_synthetic` 或 `target_environment` 分类。目标策略要求报告分类一致，本地合成报告永远得到 `SLO_GATE_BLOCKED`。
- 目标策略要求 40 位十六进制干净提交、`sha256:` 前缀的 64 位镜像摘要、合法 UTC 起止时间且结束不早于开始、非空且格式安全的负责人与复核人、策略声明的 `requiredMetadata`，以及阶段数满足 `minimumStages` 且每档 `clients >= 1`、`seconds >= 5`。
- `requirePrometheusSnapshots` 为真时要求快照样本数非零、`values` 长度一致且每个样本包含合法 UTC 时间与指标字典。
- 任一阈值或分母不满足、报告结果非 `PASS`、字段缺失、类型错误或分类不符时，状态为 `SLO_GATE_BLOCKED` 并以非零退出码结束。满足时目标分类状态为 `AUTOMATED_TARGET_SLO_GATE_PASSED`，本地参考状态为 `LOCAL_SLO_REFERENCE_PASSED`。
- 报告固定声明 `productionReleaseAuthorized: false`。自动门禁通过只表示该报告在给定策略下满足数值门槛，不能替代 P3 具名负责人评审、目标容量结论或正式发布授权。

## 测量口径

每个 Run 客户端各自循环异步提交和轮询至终态，另有两条独立 Markdown 上传流和目录、检索、引用问答各一条请求流。读取流每次请求完成后等待 100 ms。闭环负载的每秒成功数使用包含排空的墙钟时间。accept、completion 和 endToEnd 对应同一批 Run 的不同阶段，不能相加。P50、P95、P99 为成功请求的最近秩分位，失败单列。dispatchMs 使用数据库时钟对比任务可用和首次启动时刻。

API 连接池、排队、租约、解析槽位和 Worker 心跳来自实际 Prometheus 导出。CPU 百分比和内存 MiB 使用 docker stats 轮询，CPU 可超过 100%。采样间隔包含采集本身的耗时，最大采样值可能错过瞬时峰值。受理 P95、调度 P95 和一次租约到期接管与架构设计值分开比较，任一参考值超标应调查。PASS 表示演练行为断言通过，不能替代生产放行。

## 注入与边界

- 六个相同幂等键并发请求应只有一次供应商调用和一次结算。相同键改输入应返回 409。
- 模型先返回 429，再触发超时，备用模型成功且费用标记估算。检查实际调用顺序、Retry-After 和恢复后的主模型。
- 停止解析器后上传应返回 503 且无文档写入。重启后重新上传并检索。
- 用短事务锁住个人访问决定表，观察 API 池占满、等待、超时和解锁后的恢复。独立停止数据库，验证聚合指标失效、恢复和后续 Run。
- 暂停一个 Worker，确认另一个同时持有 PREPARED 和 SUBMITTED，再对其发送 SIGKILL。幸存者只能接管尚未提交的任务。已发出的调用保持外部结果未知并等待对账。

## 统一 RC1 本地实测

2026-12-22 UTC 在提交 `6ad0dda2cbac7818660fb604e23c6e4ca0552e02` 与镜像 `sha256:034d26ddf87d5a789acea3f48d356b57388c4a412b1da1441449cb4c29dae809` 上执行 60 秒、4 个 Run 客户端演练，完整报告见 [stability.json](evidence/rc1/stability/stability.json) 与 [stability.md](evidence/rc1/stability/stability.md)。

| 项目 | 结果 |
|---|---|
| 环境 | Colima Linux `arm64`，2 CPU，4095643648 字节内存，PostgreSQL 18.6，合成模型与本地向量桩 |
| 请求 | catalog 545、accept 1077、completion 1077、endToEnd 1077、search 532、answer 532、upload 397，全部零错误 |
| 吞吐 | accept 与 completion 17.884 次/秒，upload 6.592 次/秒，search 与 answer 8.834 次/秒 |
| 延迟 | accept P95 28.363 ms，completion P95 244.364 ms，endToEnd P95 269.55 ms，upload P95 465.416 ms，search P95 26.036 ms，answer P95 33.449 ms |
| 调度与接管 | dispatch P95 60.497 ms，SIGKILL 后租约到期到第二轮启动 17.528 ms |
| 资源 | API CPU 最大 39.83%，Worker 最大约 15%，PostgreSQL CPU 最大 35.32%，解析器最大 144.09% |
| 故障注入 | 幂等、模型 429/超时/fallback、解析器停机、连接池耗尽、数据库中断、SIGKILL 接管全部通过，资源清理成功 |

这些结果来自本地 2 CPU 合成环境，只用于证明驱动、故障注入和基线行为可重复，不能当作目标生产容量、长稳或 SLO 承诺。

生产准入仍需使用批准的目标实例、限额和语料，运行多档并发、足量持续负载和重复故障试验，记录各档原始分母、错误预算、SSE 时延、容量拐点与资源余量。真实模型、持续长稳、告警路由与值班响应需要独立证据。

## RC2 工具增量与本地验证边界

`codex/v0.3-soak-ops` 在 RC1 稳定性驱动基础上补充多档阶段、Prometheus 快照采集、六条恢复时间汇总、四类延迟直方图与 SLO 报告生成器。分支上 Python 契约测试 30 项通过，JDK 25 与隔离 PostgreSQL 18.6 执行 `./mvnw -B -ntp clean verify` 共 146 项通过、零失败、零错误、零跳过，Prometheus 2.55.1 `promtool check rules` 识别 42 条规则成功。这些结果仅证明仓库内驱动、契约和规则语法，目标 Prometheus、目标容量、长稳、真实值班触发、Alertmanager 去重/静默/升级演练及 P3/P4 结论仍待目标环境验收。本地短时演练不能标记为生产能力证据，也不构成发布授权。

### RC2 统一候选本地实测

2026-12-22 UTC 在 RC2 统一候选镜像 `ai-capability-platform:0.3.0-rc2-e69e052`（提交 `e69e052df24dd71ab69b1772ff5bf20c92c6031a`，镜像 ID `sha256:a9d83141b97e8b067679079540fb5ab305979e1a6676830f2ddf7195492d1708`）上重跑演练，驱动脚本为 `d883e75` 的 `dev/check-stability.py`（SHA-256 `e2f7f7b3d2809e03211e073f65b84b225ce3e46c06caf6ec4e595916741edd3b`），全部 PASS、零错误、资源已清理。

| 演练 | 结果 | 报告 |
|---|---|---|
| 60 秒、4 客户端 | catalog 550、accept 1108、completion 1108、endToEnd 1108、search 539、answer 539、upload 409 全部零错误；accept P95 22.866 ms、P99 43.933 ms，completion P95 233.234 ms，upload P95 385.474 ms，dispatch P95 58.947 ms；接管 expiryToStart 40.409 ms；全部故障注入通过 | [stability.json](evidence/rc2/stability/stability.json)（SHA-256 `e457425f30b239bbf6f00e8640939eef744ed5ab7e22f265f8d4bd52c5b8937c`）、[stability.md](evidence/rc2/stability/stability.md) |
| 2/4/6 客户端各 15 秒 | 总体 accept 792 次零错误、P95 25.412 ms，dispatch P95 89.689 ms；各档 accept P95 分别为 34.946、21.631、24.708 ms，队列采样最大 2、1、4；全部故障注入通过 | [stability.json](evidence/rc2/stability-staged/stability.json)（SHA-256 `b3c02480d1730c8b5fbc8bbd32d3df92f236408c2181b61a3c6ac33ce459865b`）、[stability.md](evidence/rc2/stability-staged/stability.md) |

六条恢复时间（60 秒演练）：parserRestartToSearch 3356.516 ms、poolUnlockToSuccess 15.903 ms、databaseRestartToRead 8017.983 ms、databaseRestartToRun 8269.93 ms、takeoverExpiryToStart 40.409 ms、takeoverKillToSuccess 6176.832 ms。SLO 参考仅本地：accept 22.866/150 ms、dispatch 58.947/100 ms、takeover 40.409/10000 ms，流式转发未测。

集成复验发现驱动脚本原硬编码 Flyway 最高版本为 15，与 RC2 新增 V16 冲突；已在 `d883e75` 改为按 `src/main/resources/db/migration/V*__*.sql` 动态校验连续版本并断言数据库已应用到最高版本，新增契约测试。详细记录见 [RC2 隔离演练摘要](evidence/rc2/drills.md)。这些结果仍仅代表本地 2 CPU 合成环境，不改变 P3/P4 的目标环境阻断结论。
