# 监控、指标与告警

本文说明服务端点、已核对的 Prometheus 指标、告警规则和生产接入边界。告警默认值用于建立首轮运行基线，目标环境完成压测后应根据实际 SLO、硬件规格和外部模型时延调整。

## 端点与访问控制

| 端点 | 鉴权 | 用途 |
|---|---|---|
| `/actuator/health` | 匿名 | 聚合健康状态，响应不包含组件细节 |
| `/actuator/health/liveness` | 匿名 | 进程存活探测 |
| `/actuator/health/readiness` | 匿名 | 接收流量前的就绪探测 |
| `/actuator/prometheus` | 开发模式开放，JWT 模式要求 `platform.metrics.read` | Prometheus 文本格式指标 |

JWT 模式下，抓取身份需持有标准 `scope` 或 `scp` 中的 `platform.metrics.read`。无令牌返回 401，普通业务令牌返回 403。请使用独立的监控服务身份，并将令牌放在 Prometheus 可读的密钥文件或部署平台注入的文件中。不要把令牌写入 `compose.yaml`、仓库文件、URL 参数或抓取日志。

Prometheus 抓取示例：

```yaml
scrape_configs:
  - job_name: ai-capability-platform-api
    metrics_path: /actuator/prometheus
    scheme: https
    authorization:
      type: Bearer
      credentials_file: /etc/prometheus/secrets/platform-metrics-token
    static_configs:
      - targets:
          - platform-api.example.internal
```

`credentials_file` 中只放令牌原文，Prometheus 会发送 `Authorization: Bearer <token>`。JWT 具有有效期，部署平台需要轮换文件中的令牌并重载抓取配置。生产网络应限制抓取来源，并通过反向代理或内网入口保护管理端点。当前 API 的管理端点和业务接口共用 8080 端口。

Worker 在 Compose 中以 `SPRING_MAIN_WEB_APPLICATION_TYPE=none` 运行，不开放 HTTP 监听端口，因此 Prometheus 不直接抓取 Worker。Worker 将 Run、工作流和评测三类实例心跳写入 `platform_worker_heartbeats`，API 定时调用只读聚合函数并把快照注册为 Micrometer Gauge，由现有 `/actuator/prometheus` 导出。Worker 失联、在途租约过期、队列积压和最老任务年龄均可在同一个抓取目标上观察。

## 已核对的指标

在候选代码 `0f3f319` 上使用隔离 PostgreSQL 18.6 和临时 API 抓取了 `/actuator/prometheus`，确认以下基础指标名称与标签。`codex/v0.3-operations` 的 `RuntimeOperationalMetricsIntegrationTest` 继续核对新增运行队列指标在真实 `/actuator/prometheus` 输出中的名称、标签和数值。解析计数器与耗时序列在首次解析后出现，`knowledge_parser_rejected_total` 在并发拒绝后出现。数据安全工作流另以真实 clamd 1.5.5/28210 验证了扫描槽位、拒绝计数和带 `result` 标签的扫描耗时序列。

| 领域 | 指标示例 | 说明 |
|---|---|---|
| 抓取存活 | `up{job="ai-capability-platform-api"}` | Prometheus 自身生成的抓取状态 |
| HTTP | `http_server_requests_seconds_bucket`、`_count`、`_sum`、`_max` | 标签包含 `method`、`uri`、`status`、`outcome`，直方图额外带 `le` |
| 数据库连接池 | `hikaricp_connections_active`、`hikaricp_connections_max`、`hikaricp_connections_pending`、`hikaricp_connections_timeout_total`、`hikaricp_connections_acquire_seconds_max` | 标签包含 `pool` |
| 模型调用 | `platform_model_latency_seconds_bucket`、`_count`、`_sum`、`_max` | 单次模型尝试耗时，标签仅包含 `provider`、`operation` 等低基数维度，不含租户、Run、请求标识或提示词 |
| 解析隔离 | `knowledge_parser_available`、`knowledge_parser_rejected_total`、`knowledge_parser_duration_seconds_bucket`、`_count`、`_sum`、`_max` | 耗时序列带 `result` 标签，例如 `success`、`PARSER_TIMEOUT`、`PARSER_UNAVAILABLE`、`INVALID_KNOWLEDGE_FILE`、`KNOWLEDGE_FILE_TOO_LARGE`；`PARSER_BUSY` 由拒绝计数器记录 |
| 文件扫描 | `knowledge_scan_available`、`knowledge_scan_rejected_total`、`knowledge_scan_duration_seconds_bucket`、`_count`、`_sum`、`_max` | 耗时序列带 `result` 标签，包括 `success`、`FILE_REJECTED` 和 `FILE_SCAN_UNAVAILABLE` |
| 任务队列 | `platform_work_backlog`、`platform_work_oldest_age_seconds` | 标签固定为 `kind` 和 `state`，覆盖 Run、工作流、评测的固定状态组合 |
| 过期租约 | `platform_work_expired_leases` | 标签为 `kind`，统计 `RUNNING` 且租约已过期的任务 |
| Worker 在线 | `platform_worker_active`、`platform_worker_heartbeat_age_seconds` | 标签为 `kind`。无心跳时活跃数为 0、最新心跳年龄为 -1 |
| 聚合导出健康 | `platform_work_metrics_up`、`platform_work_metrics_age_seconds` | 无业务标签。最近一次刷新失败时保留旧快照，`up` 变为 0 |
| JVM | `jvm_memory_usage_after_gc`、`jvm_gc_overhead`、`jvm_memory_used_bytes`、`jvm_threads_live_threads` | `jvm_memory_usage_after_gc` 使用 `area="heap"` 和 `pool="long-lived"` |
| 进程与磁盘 | `process_cpu_usage`、`process_uptime_seconds`、`disk_free_bytes`、`disk_total_bytes` | 磁盘序列带 `path` 标签 |
| 安全过滤链 | `spring_security_filterchains_*`、`spring_security_authorizations_seconds_*` | 用于诊断鉴权耗时与过滤器行为 |

### 延迟直方图配置

HTTP、模型调用、解析和扫描四个 Micrometer Timer 默认启用 `percentiles-histogram`，并将计分桶作为 `slo` 桶导出为 `_bucket{le="..."}` 序列。桶边界可通过环境变量覆盖，修改后需要重启进程生效，并同步核对 Prometheus 规则窗口和目标集群的序列基数。

| 配置 | 默认值 | 说明 |
|---|---|---|
| `PLATFORM_HTTP_HISTOGRAM_BUCKETS` | `10ms,25ms,50ms,100ms,250ms,500ms,1s,2s,5s,10s` | 业务 HTTP 请求耗时桶；`/actuator/**` 抓取排除在记录规则之外 |
| `PLATFORM_MODEL_HISTOGRAM_BUCKETS` | `25ms,50ms,100ms,250ms,500ms,1s,2s,5s,10s,30s,60s,90s` | 单次模型尝试耗时桶，最高桶对齐默认 90 秒请求超时 |
| `PLATFORM_PARSER_HISTOGRAM_BUCKETS` | `10ms,25ms,50ms,100ms,250ms,500ms,1s,2s,5s,10s,15s` | 文件解析耗时桶，最高桶对齐默认 15 秒解析超时 |
| `PLATFORM_SCAN_HISTOGRAM_BUCKETS` | `10ms,25ms,50ms,100ms,250ms,500ms,1s,2s,5s,10s` | clamd 文件扫描耗时桶 |

桶配置只改变固定指标的 `le` 维度，不新增租户、用户、Run、请求或文件标识。`RuntimeOperationalMetricsIntegrationTest` 在真实 `/actuator/prometheus` 输出上核对四类 `_bucket` 序列以及禁止的高基数标签。直方图桶按进程生命周期累积，滚动发布和重启会重置计数器；分位数由 Prometheus 记录规则在 5 分钟窗口内按 `uri` 或 `result` 聚合后计算，样本不足或桶边界未覆盖时结果应结合 `_count` 与最高桶流量判断。

## 告警规则

规则文件位于 [ops/prometheus/alerts.yml](../../ops/prometheus/alerts.yml)，共 42 条规则，其中 30 条告警规则、12 条记录规则，已使用 Prometheus 2.55.1 的 `promtool check rules` 校验。12 条记录规则按 5 分钟窗口计算 HTTP、模型、解析和扫描成功耗时的 P50/P95/P99，产物名为 `platform:http_server_requests_seconds:p50|p95|p99`、`platform:model_latency_seconds:p50|p95|p99`、`platform:knowledge_parser_duration_seconds:p50|p95|p99` 与 `platform:knowledge_scan_duration_seconds:p50|p95|p99`。HTTP 记录规则排除 `/actuator/.*`；解析和扫描记录规则只统计 `result="success"`，失败与拒绝仍由计数器和告警规则观察。

队列与 Worker 规则使用聚合指标；多 API 副本导出同一份数据库快照时，规则用 `max by` 去重，避免副本数放大积压或过期租约数量。分位数告警依赖目标环境的直方图桶配置与足够样本量，默认阈值仅作为首轮基线，须在目标负载校准后调整。

隔离 Alertmanager 0.27.0 演练已在统一候选提交上实际接收并路由 `AICapabilityPlatformDatabaseConnectionTimeouts` 到 `/critical`、`AICapabilityPlatformParserRejections` 到 `/warning`，未向任何真实值班渠道发送消息。规则尚未加载到目标 Prometheus，目标集群的阈值校准、去重、静默、升级和值班触发仍待验收。

| 告警 | 条件 | 级别 | 首要动作 |
|---|---|---|---|
| `AICapabilityPlatformApiTargetDown` | API 抓取目标连续 2 分钟不可用 | critical | 检查容器、存活探针、网络与数据库依赖 |
| `AICapabilityPlatformApi5xxRateHigh` | 5xx 比例超过 5% 且错误速率超过 0.05/s，持续 10 分钟 | critical | 查看错误日志、连接池和解析器状态 |
| `AICapabilityPlatformApiP95LatencyHigh` | 业务接口 5 分钟窗口 P95 超过 1 秒，持续 10 分钟 | warning | 对比数据库、外部模型和流量变化 |
| `AICapabilityPlatformApiP99LatencyHigh` | 业务接口 5 分钟窗口 P99 超过 2.5 秒，持续 10 分钟 | critical | 检查尾部桶溢出、连接池等待、解析拒绝与上游模型超时 |
| `AICapabilityPlatformModelP95LatencyHigh` | 模型尝试 P95 超过 30 秒，持续 10 分钟 | warning | 检查供应商状态、请求超时、重试退避、fallback 与并发槽 |
| `AICapabilityPlatformModelP99LatencyHigh` | 模型尝试 P99 超过 75 秒，持续 10 分钟 | critical | 确认默认 90 秒超时桶、上游限流、降级路径与预算截止时间 |
| `AICapabilityPlatformParserP95LatencyHigh` | 成功解析 P95 超过 10 秒，持续 5 分钟 | warning | 检查解析并发、文件复杂度与解析器 CPU/内存限制 |
| `AICapabilityPlatformScannerP95LatencyHigh` | 成功扫描 P95 超过 8 秒，持续 5 分钟 | warning | 检查 clamd 特征库加载、CPU/内存和扫描并发 |
| `AICapabilityPlatformDatabasePoolSaturated` | 连接池活动占比超过 85%，持续 10 分钟 | warning | 检查慢查询、锁等待和连接预算 |
| `AICapabilityPlatformDatabaseConnectionsPending` | 5 分钟内出现连接池排队请求，并持续 5 分钟 | warning | 查看获取耗时和数据库响应 |
| `AICapabilityPlatformDatabaseConnectionTimeouts` | 10 分钟内出现连接获取超时 | critical | 先恢复数据库可用性和连接容量 |
| `AICapabilityPlatformDatabaseAcquireSlow` | 连接获取最大耗时超过 1 秒，并持续 5 分钟 | warning | 检查连接池压力和慢查询 |
| `AICapabilityPlatformParserExhausted` | 解析槽位连续 5 分钟为 0 | warning | 检查上传流量和解析并发 |
| `AICapabilityPlatformParserRejections` | 10 分钟内超过 5 次 `PARSER_BUSY` | warning | 评估解析容量或上传限流 |
| `AICapabilityPlatformParserServiceFailures` | 10 分钟内出现 `PARSER_TIMEOUT` 或 `PARSER_UNAVAILABLE` | critical | 检查隔离解析容器、Unix 套接字和资源上限 |
| `AICapabilityPlatformParserSlow` | 成功解析最大耗时超过 10 秒，持续 5 分钟 | warning | 检查文件复杂度、CPU 配额和超时配置 |
| `AICapabilityPlatformScannerExhausted` | 扫描槽位连续 5 分钟为 0 | warning | 检查上传突发、clamd 延迟和扫描并发 |
| `AICapabilityPlatformScannerRejections` | 10 分钟内超过 5 次 `FILE_SCAN_BUSY` | warning | 检查 clamd 资源与上传限流 |
| `AICapabilityPlatformScannerServiceFailures` | 10 分钟内出现 `FILE_SCAN_UNAVAILABLE` 并持续 2 分钟 | critical | 恢复 clamd、Unix 套接字或超时配置 |
| `AICapabilityPlatformScannerSlow` | 成功扫描最大耗时超过 8 秒，持续 5 分钟 | warning | 检查特征库加载、CPU、内存和扫描超时 |
| `AICapabilityPlatformJvmHeapPressure` | GC 后老年代占用超过 90%，持续 10 分钟 | warning | 检查内存增长、容器限额和堆配置 |
| `AICapabilityPlatformGcOverheadHigh` | GC 时间占比超过 25%，持续 10 分钟 | warning | 检查分配速率和堆大小 |
| `AICapabilityPlatformDiskSpaceLow` | API 运行目录可用空间低于 10%，持续 10 分钟 | warning | 检查日志、临时目录和数据库卷 |
| `AICapabilityPlatformOperationalMetricsUnavailable` | 聚合指标刷新连续 5 分钟失败 | warning | 检查数据库连接、V14 迁移与应用日志 |
| `AICapabilityPlatformOperationalMetricsStale` | 刷新标志仍为成功，但最近成功已超过 90 秒并持续 5 分钟 | warning | 检查调度线程和数据库查询阻塞 |
| `AICapabilityPlatformWorkerAbsent` | 某个 `kind` 的活跃 Worker 连续 5 分钟为 0 | critical | 检查对应 Worker 进程、心跳写入和数据库连接 |
| `AICapabilityPlatformWorkerHeartbeatStale` | 某个 `kind` 最新心跳超过 90 秒并持续 2 分钟 | warning | 检查 Worker 存活、心跳阈值和写入权限 |
| `AICapabilityPlatformWorkBacklogHigh` | 某类 `QUEUED` 或 `WAITING_APPROVAL` 任务超过 100 个并持续 10 分钟 | warning | 检查 Worker 吞吐、外部依赖、预算与审批滞留 |
| `AICapabilityPlatformOldestWorkStuck` | 最老的可执行或运行中任务年龄超过 600 秒并持续 10 分钟 | warning | 检查租约、截止扫描与上游调用 |
| `AICapabilityPlatformExpiredWorkerLeases` | 某类任务存在过期租约并持续 5 分钟 | critical | 检查领取、续租竞争和数据库锁等待 |

在 Prometheus 配置中加载规则并校验语法：

```yaml
rule_files:
  - /etc/prometheus/rules/ai-capability-platform-alerts.yml
```

```bash
docker run --rm --entrypoint promtool \
  -v "$PWD/ops/prometheus:/rules:ro" \
  prom/prometheus:v2.55.1 \
  check rules /rules/alerts.yml
```

## Worker 与队列观测

Worker 不具备 HTTP 端口，因此由 `DatabaseWorkerHeartbeat` 将本进程的 Run、工作流、评测 Worker 标识和类别写入 `platform_worker_heartbeats`。心跳使用数据库 `clock_timestamp()`，每 10 秒刷新；正常停机注销自身记录，异常退出留下的记录在保留期后由其他 Worker 清理，并先经过失联阈值。表中只有 Worker 标识、类别、启动时间和最近心跳时间，不含租户、用户、应用或任务内容。

API 内的 `RuntimeOperationalMetrics` 独立于业务调度线程，按 `PLATFORM_METRICS_REFRESH_INTERVAL` 查询两个 `SECURITY DEFINER` 聚合函数。函数由迁移角色拥有，使用受限 `search_path`，只允许可信平台会话执行，且只返回固定分组聚合值。普通运行账号缺少租户上下文时仍不能直接读取 `ai_runs`、工作流或评测表；指标查询不返回租户、应用、Run 标识或任何原文。

| 配置 | 默认值 | 约束与含义 |
|---|---|---|
| `PLATFORM_WORKER_HEARTBEAT_INTERVAL` | `PT10S` | 1 秒至 1 分钟，Worker 写入心跳的间隔 |
| `PLATFORM_WORKER_STALE_THRESHOLD` | `PT30S` | 至少为心跳间隔的 2 倍，最大 1 小时；超过该年龄的心跳不计入活跃数 |
| `PLATFORM_METRICS_REFRESH_INTERVAL` | `PT15S` | 1 秒至 5 分钟，API 刷新聚合快照的间隔 |
| `PLATFORM_WORKER_HEARTBEAT_RETENTION` | `PT1H` | 至少为失联阈值的 2 倍，最大 30 天；超期心跳记录被清理 |

固定指标标签组合如下：

| `kind` | `state` |
|---|---|
| `run` | `QUEUED`、`RUNNING` |
| `workflow` | `QUEUED`、`RUNNING`、`WAITING_APPROVAL` |
| `evaluation` | `QUEUED`、`RUNNING` |

`platform_work_backlog` 和 `platform_work_oldest_age_seconds` 对每个固定组合始终导出序列，空队列为 0。`platform_work_expired_leases` 按 `kind` 导出 `RUNNING` 任务中 `lease_expires_at <= clock_timestamp()` 的数量。`platform_worker_active` 按 `kind` 统计在失联阈值内上报心跳的 Worker 数；`platform_worker_heartbeat_age_seconds` 返回最新一条心跳的年龄，从未上报时返回 -1。

最近一次刷新失败时，上一次成功快照继续保留，`platform_work_metrics_up` 变为 0，`platform_work_metrics_age_seconds` 继续增长；从未成功时年龄为 -1。下一次刷新成功后自动恢复为 1。该语义避免数据库短暂抖动把积压和活跃 Worker 静默归零。

多 API 副本会分别抓取到同一数据库的全局快照，因此跨副本聚合规则应使用 `max by (kind, state)` 或 `max by (kind)`，不要直接用 `sum`。Prometheus 自身生成的 `up` 只说明 API 抓取成功，不能替代 `platform_work_metrics_up`、Worker 心跳或队列年龄。可用以下查询核对快照：

```promql
max by (kind, state) (platform_work_backlog{job="ai-capability-platform-api"})
max by (kind, state) (platform_work_oldest_age_seconds{job="ai-capability-platform-api"})
max by (kind) (platform_work_expired_leases{job="ai-capability-platform-api"})
platform_worker_active{job="ai-capability-platform-api"}
platform_worker_heartbeat_age_seconds{job="ai-capability-platform-api"}
platform_work_metrics_up{job="ai-capability-platform-api"}
```

持续积压时先核对目标 `kind` 的 Worker 活跃数和心跳，再检查对应队列的过期租约、最老任务截止时间与上游容量，随后评估 `PLATFORM_RUNTIME_MAXIMUM_PARALLEL_RUNS`、连接池与外部模型限流。不要仅凭容器运行状态判断 Worker 正常。

## 排障路径

### 抓取目标不可用

1. 检查 API 容器或进程状态、最近退出原因和重启次数。
2. 访问 `/actuator/health/liveness` 与 `/actuator/health/readiness`。存活成功但就绪失败时优先检查数据库连接和 Flyway 状态。
3. JWT 模式下核对抓取令牌的作用域与有效期，确认 401 和 403 的区别。
4. 检查 Prometheus 与 API 之间的网络、TLS、代理和来源限制。

### HTTP 5xx 与平均延迟

1. 按 `uri` 和 `status` 查看 `http_server_requests_seconds_count`，确认受影响的接口范围。
2. 查看 `platform:http_server_requests_seconds:p95` 与 `:p99` 记录规则，确认长尾来自哪些接口，并检查最高桶 `le="10s"` 的累计比例判断是否溢出。
3. 对照数据库连接池、解析器失败计数、模型耗时直方图和容器 CPU、内存。
4. 模型调用异常通常表现为异步 Run 失败或同步等待失败，应结合 Run 错误码、上游状态和额度核对。
5. 如果错误与近期发布相关，按[发布与回滚](release-and-rollback.md)停止继续放量并评估回滚产物。

### 数据库连接池

1. 对活动连接、等待连接、获取超时和获取耗时做联合判断。
2. 使用数据库监控检查长事务、锁等待、慢查询和连接总数。
3. 增加 `PLATFORM_DATABASE_POOL_SIZE` 前先核对 API 副本数、Worker 副本数和数据库 `max_connections`，避免把压力转移到数据库。

### 文件解析

1. `knowledge_parser_available` 表示 API 侧可用解析槽位，不会因外部解析容器退出而变为 0。
2. 解析容器不可用通常表现为 `result="PARSER_UNAVAILABLE"` 增加和上传返回 503。
3. 检查解析器容器健康状态、私有卷、Unix 套接字权限、超时和 CPU、内存限制。
4. `INVALID_KNOWLEDGE_FILE` 反映用户文件格式问题，不应按系统故障处理。

### 文件扫描

1. `knowledge_scan_available` 表示 API 侧扫描槽位。`FILE_SCAN_BUSY` 在上限耗尽时产生，应结合上传突发和 clamd 扫描耗时判断容量。
2. `knowledge_scan_duration_seconds_count{result="FILE_REJECTED"}` 表示 clamd 识别出恶意内容，接口返回 422 且不会写入原件、修订或索引。该计数可用于安全趋势分析，不应把单次用户上传直接等同于服务故障。
3. `FILE_SCAN_UNAVAILABLE` 包含 clamd 套接字不可达、响应异常和超时。上传返回 503 并 fail-closed，不能绕过扫描继续解析。
4. 检查 clamd 容器或服务状态、Unix 套接字权限、官方特征库更新时间、CPU/内存余量和 `PLATFORM_KNOWLEDGE_SCAN_TIMEOUT`。真实 EICAR 演练会故意产生一次 `FILE_REJECTED`，应在验收环境中与生产告警分开核对。

### JVM 与磁盘

1. 结合 `jvm_memory_usage_after_gc`、`jvm_gc_overhead` 和容器内存限制判断内存压力。
2. 检查 `jvm_threads_live_threads`、线程转储和解析子进程是否异常增长。
3. 磁盘压力优先检查容器日志、临时目录、数据库卷和备份文件留存。

### Worker 心跳与队列指标异常

1. 若 `platform_work_metrics_up` 为 0，确认 API 与数据库连通、Flyway 已应用至 V14，并检查日志中的聚合查询错误。
2. 若活跃 Worker 为 0 或心跳年龄持续增长，检查对应 Worker 容器、任务池、数据库写入权限与 `platform_worker_heartbeats` 记录。
3. 若存在过期租约，核对 Worker 停机日志、续租间隔与数据库锁等待。不要直接修改租约字段掩盖故障。
4. 若最老任务年龄升高而 Worker 在线，沿 `kind`、`state` 对照 Worker 并发、外部调用时延、审批等待与预算滞留。
5. 发布后调整心跳或告警阈值时，同步核对 `PLATFORM_WORKER_STALE_THRESHOLD` 与 Prometheus 规则，避免指标判定和路由阈值不一致。

## 接入验收清单

- Prometheus 能分别验证无令牌 401、普通业务令牌 403、监控作用域 200。
- API 目标为 `UP`，规则文件通过 `promtool check rules`。
- 抓取输出包含 HTTP、模型、解析和扫描四类直方图 `_bucket`，且无租户、用户、Run、请求或文件标识标签。
- 模拟 5xx、解析器停止和连接池压力时，对应告警能进入 firing 并路由到值班渠道。
- 通过暂停 API 聚合刷新、暂停某类 Worker、制造队列积压和过期租约，验证告警进入 firing 并恢复。
- 在目标 Prometheus 上验证 12 条记录规则产出 P50/P95/P99，并按 `docs/production-readiness/stability.md` 的分档长稳与 SLO 报告流程校准备份阈值。
- 告警通知不包含令牌、请求正文或文档内容。
- 发布与回滚过程覆盖 Prometheus 抓取中断和恢复。
- 目标环境完成负载测试后校准阈值，并记录实际测得的吞吐、P95、连接池水位和解析耗时。
