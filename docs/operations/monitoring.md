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

Worker 在 Compose 中以 `SPRING_MAIN_WEB_APPLICATION_TYPE=none` 运行，不开放 HTTP 监听端口，因此 Prometheus 无法直接抓取 Worker。当前也没有队列深度、最老任务等待时间或租约续期失败的自定义指标。需要通过数据库只读监控、容器运行状态和日志补齐这部分观测能力。

## 已核对的指标

在候选代码 `0f3f319` 上使用隔离 PostgreSQL 18.6 和临时 API 抓取了 `/actuator/prometheus`。以下指标名和标签来自真实输出。解析计数器与耗时序列在首次解析后出现，`knowledge_parser_rejected_total` 在并发拒绝后出现。v0.3 数据安全分支另以真实 clamd 1.5.5/28210 验证了扫描槽位、拒绝计数和带 `result` 标签的扫描耗时序列。

| 领域 | 指标示例 | 说明 |
|---|---|---|
| 抓取存活 | `up{job="ai-capability-platform-api"}` | Prometheus 自身生成的抓取状态 |
| HTTP | `http_server_requests_seconds_count`、`_sum`、`_max` | 标签包含 `method`、`uri`、`status`、`outcome`。当前端点没有直方图 `_bucket` 序列 |
| 数据库连接池 | `hikaricp_connections_active`、`hikaricp_connections_max`、`hikaricp_connections_pending`、`hikaricp_connections_timeout_total`、`hikaricp_connections_acquire_seconds_max` | 标签包含 `pool` |
| 解析隔离 | `knowledge_parser_available`、`knowledge_parser_rejected_total`、`knowledge_parser_duration_seconds_count`、`_sum`、`_max` | 耗时序列带 `result` 标签，例如 `success`、`PARSER_TIMEOUT`、`PARSER_UNAVAILABLE`、`INVALID_KNOWLEDGE_FILE`、`KNOWLEDGE_FILE_TOO_LARGE`；`PARSER_BUSY` 由拒绝计数器记录 |
| 文件扫描 | `knowledge_scan_available`、`knowledge_scan_rejected_total`、`knowledge_scan_duration_seconds_count`、`_sum`、`_max` | 耗时序列带 `result` 标签，包括 `success`、`FILE_REJECTED` 和 `FILE_SCAN_UNAVAILABLE` |
| JVM | `jvm_memory_usage_after_gc`、`jvm_gc_overhead`、`jvm_memory_used_bytes`、`jvm_threads_live_threads` | `jvm_memory_usage_after_gc` 使用 `area="heap"` 和 `pool="long-lived"` |
| 进程与磁盘 | `process_cpu_usage`、`process_uptime_seconds`、`disk_free_bytes`、`disk_total_bytes` | 磁盘序列带 `path` 标签 |
| 安全过滤链 | `spring_security_filterchains_*`、`spring_security_authorizations_seconds_*` | 用于诊断鉴权耗时与过滤器行为 |

HTTP 端点只导出 `_count`、`_sum` 与 `_max`。告警规则使用平均响应时间，无法据此计算真实 P95 或 P99。若目标环境需要按分位数设告警，应先在应用配置中启用对应的直方图桶并重新核验指标。

## 告警规则

规则文件位于 [ops/prometheus/alerts.yml](../../ops/prometheus/alerts.yml)。它只引用上表已确认存在的指标，不包含虚构的队列或 Worker 指标。

v0.3 数据安全分支的规则文件包含 18 条规则，已通过 `promtool check rules`。新增扫描槽位、拒绝计数、不可用和慢扫描告警。规则尚未加载到目标 Prometheus，也未完成到值班渠道的触发演练。

| 告警 | 条件 | 级别 | 首要动作 |
|---|---|---|---|
| `AICapabilityPlatformApiTargetDown` | API 抓取目标连续 2 分钟不可用 | critical | 检查容器、存活探针、网络与数据库依赖 |
| `AICapabilityPlatformApi5xxRateHigh` | 5xx 比例超过 5% 且错误速率超过 0.05/s，持续 10 分钟 | critical | 查看错误日志、连接池和解析器状态 |
| `AICapabilityPlatformApiMeanLatencyHigh` | 业务接口平均耗时超过 1.5 秒，持续 10 分钟 | warning | 对比数据库、外部模型和流量变化 |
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

Worker 的停机与租约语义由自动化测试和真实信号演练验证，运行期观测仍需依赖数据库聚合查询。以下查询只返回聚合数量和时长，应由 DBA 使用受控只读账号执行。该账号需要经过批准的跨租户读取能力，不要把迁移账号或运行账号交给监控系统。

普通 Run 的积压与过期租约：

```sql
SELECT r.status,
       count(*) AS run_count,
       min(r.created_at) AS oldest_created_at,
       round(max(extract(epoch FROM (clock_timestamp() - r.created_at)))) AS oldest_age_seconds,
       count(*) FILTER (
         WHERE r.status = 'RUNNING' AND r.lease_expires_at <= clock_timestamp()
       ) AS expired_leases
FROM ai_runs r
WHERE r.status IN ('QUEUED', 'RUNNING')
GROUP BY r.status
ORDER BY r.status;
```

工作流和评测积压：

```sql
SELECT 'workflow' AS kind,
       status,
       count(*) AS total,
       min(created_at) AS oldest_created_at
FROM platform_workflow_runs
WHERE status IN ('QUEUED', 'RUNNING', 'WAITING_APPROVAL')
GROUP BY status
UNION ALL
SELECT 'evaluation' AS kind,
       status,
       count(*) AS total,
       min(created_at) AS oldest_created_at
FROM platform_evaluation_runs
WHERE status IN ('QUEUED', 'RUNNING')
GROUP BY status
ORDER BY kind, status;
```

持续积压时先核对 Worker 进程和数据库连接，再评估 `PLATFORM_RUNTIME_MAXIMUM_PARALLEL_RUNS`、外部模型限流、最老任务截止时间与上游容量。不要仅凭容器运行状态判断 Worker 正常。

## 排障路径

### 抓取目标不可用

1. 检查 API 容器或进程状态、最近退出原因和重启次数。
2. 访问 `/actuator/health/liveness` 与 `/actuator/health/readiness`。存活成功但就绪失败时优先检查数据库连接和 Flyway 状态。
3. JWT 模式下核对抓取令牌的作用域与有效期，确认 401 和 403 的区别。
4. 检查 Prometheus 与 API 之间的网络、TLS、代理和来源限制。

### HTTP 5xx 与平均延迟

1. 按 `uri` 和 `status` 查看 `http_server_requests_seconds_count`，确认受影响的接口范围。
2. 对照数据库连接池、解析器失败计数和容器 CPU、内存。
3. 模型调用异常通常表现为异步 Run 失败或同步等待失败，应结合 Run 错误码、上游状态和额度核对。
4. 如果错误与近期发布相关，按[发布与回滚](release-and-rollback.md)停止继续放量并评估回滚产物。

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

## 接入验收清单

- Prometheus 能分别验证无令牌 401、普通业务令牌 403、监控作用域 200。
- API 目标为 `UP`，规则文件通过 `promtool check rules`。
- 模拟 5xx、解析器停止和连接池压力时，对应告警能进入 firing 并路由到值班渠道。
- 告警通知不包含令牌、请求正文或文档内容。
- 发布与回滚过程覆盖 Prometheus 抓取中断和恢复。
- 目标环境完成负载测试后校准阈值，并记录实际测得的吞吐、P95、连接池水位和解析耗时。
