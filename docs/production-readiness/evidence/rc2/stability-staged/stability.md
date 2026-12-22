# 候选镜像隔离稳定性测量

本地演练结果 **PASS**。仅使用合成负载，生产准入保持 **NO-GO**。

候选提交 `e69e052df24dd71ab69b1772ff5bf20c92c6031a`，镜像 ID `sha256:a9d83141b97e8b067679079540fb5ab305979e1a6676830f2ddf7195492d1708`。
测试持续负载计划 45 秒，Run 客户端 6 个。
完整数据见 [stability.json](stability.json)，SHA-256 为 `b3c02480d1730c8b5fbc8bbd32d3df92f236408c2181b61a3c6ac33ce459865b`。

## 多档负载阶段

| 阶段 | Run 客户端 | 秒 | accept 次数 | accept P95 ms | completion P95 ms | upload P95 ms |
|---|---:|---:|---:|---:|---:|---:|
| 1 | 2 | 15 | 143 | 34.946 | 241.455 | 353.122 |
| 2 | 4 | 15 | 281 | 21.631 | 232.087 | 360.539 |
| 3 | 6 | 15 | 368 | 24.708 | 328.551 | 420.07 |

| 请求 | 次数 | 错误率 | 成功数/秒 | P50 ms | P95 ms | P99 ms |
|---|---:|---:|---:|---:|---:|---:|
| catalog | 414 | 0.00% | 9.044 | 4.474 | 11.014 | 27.269 |
| accept | 792 | 0.00% | 17.302 | 9.095 | 25.412 | 54.626 |
| completion | 792 | 0.00% | 17.302 | 219.538 | 324.418 | 332.702 |
| endToEnd | 792 | 0.00% | 17.302 | 228.997 | 334.205 | 357.192 |
| search | 403 | 0.00% | 8.804 | 6.179 | 25.389 | 44.703 |
| answer | 403 | 0.00% | 8.804 | 6.002 | 21.789 | 45.605 |
| upload | 314 | 0.00% | 6.86 | 282.239 | 369.66 | 465.48 |

## 持续负载资源采样

| 指标 | 样本数 | P50 | 最大值 |
|---|---:|---:|---:|
| activeWorkers | 45 | 2.0 | 2.0 |
| apiCpuPercent | 7 | 18.08 | 25.83 |
| apiMemoryMiB | 7 | 209.5 | 210.1 |
| expiredLeases | 45 | 0.0 | 0.0 |
| metricsUp | 45 | 1.0 | 1.0 |
| oldestSeconds | 45 | 0.0 | 0.0 |
| parserCpuPercent | 7 | 133.29 | 150.23 |
| parserFree | 45 | 0.0 | 2.0 |
| parserMemoryMiB | 7 | 103.7 | 112.6 |
| poolActive | 45 | 0.0 | 4.0 |
| poolMax | 45 | 4.0 | 4.0 |
| poolPending | 45 | 0.0 | 0.0 |
| postgresCpuPercent | 7 | 16.72 | 21.37 |
| postgresMemoryMiB | 7 | 119.4 | 128.9 |
| queue | 45 | 1.0 | 4.0 |
| worker0CpuPercent | 7 | 6.71 | 8.06 |
| worker0MemoryMiB | 7 | 162.4 | 163.0 |
| worker1CpuPercent | 7 | 6.85 | 17.23 |
| worker1MemoryMiB | 7 | 161.6 | 162.1 |

## 恢复时间

| 路径 | 毫秒 |
|---|---:|
| parserRestartToSearchMs | 3387.394 |
| poolUnlockToSuccessMs | 15.086 |
| databaseRestartToReadMs | 547.21 |
| databaseRestartToRunMs | 1148.848 |
| takeoverExpiryToStartMs | 36.861 |
| takeoverKillToSuccessMs | 6127.477 |

## 本地 SLO 参考

异步受理含回环网络，调度从数据库就绪到首次领取。接管只测一次，流式转发未测。
本地观察不代表生产分位数或容量承诺。

| 路径 | 实测 ms | 设计参考 ms |
|---|---:|---:|
| accept | 25.412 | 150 |
| dispatch | 89.689 | 100 |
| takeover | 36.861 | 10000 |
