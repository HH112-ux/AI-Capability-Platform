# 候选镜像隔离稳定性测量

本地演练结果 **PASS**。仅使用合成负载，生产准入保持 **NO-GO**。

候选提交 `e69e052df24dd71ab69b1772ff5bf20c92c6031a`，镜像 ID `sha256:a9d83141b97e8b067679079540fb5ab305979e1a6676830f2ddf7195492d1708`。
测试持续负载计划 60 秒，Run 客户端 4 个。
完整数据见 [stability.json](stability.json)，SHA-256 为 `e457425f30b239bbf6f00e8640939eef744ed5ab7e22f265f8d4bd52c5b8937c`。

## 多档负载阶段

| 阶段 | Run 客户端 | 秒 | accept 次数 | accept P95 ms | completion P95 ms | upload P95 ms |
|---|---:|---:|---:|---:|---:|---:|
| 1 | 4 | 60 | 1108 | 22.866 | 233.234 | 385.474 |

| 请求 | 次数 | 错误率 | 成功数/秒 | P50 ms | P95 ms | P99 ms |
|---|---:|---:|---:|---:|---:|---:|
| catalog | 550 | 0.00% | 9.127 | 4.518 | 12.27 | 21.924 |
| accept | 1108 | 0.00% | 18.386 | 8.901 | 22.866 | 43.933 |
| completion | 1108 | 0.00% | 18.386 | 219.035 | 233.234 | 264.275 |
| endToEnd | 1108 | 0.00% | 18.386 | 227.671 | 256.124 | 305.468 |
| search | 539 | 0.00% | 8.944 | 5.797 | 21.543 | 50.199 |
| answer | 539 | 0.00% | 8.944 | 5.955 | 21.335 | 41.228 |
| upload | 409 | 0.00% | 6.787 | 284.685 | 385.474 | 499.583 |

## 持续负载资源采样

| 指标 | 样本数 | P50 | 最大值 |
|---|---:|---:|---:|
| activeWorkers | 59 | 2.0 | 2.0 |
| apiCpuPercent | 9 | 16.29 | 32.29 |
| apiMemoryMiB | 9 | 209.4 | 210.2 |
| expiredLeases | 59 | 0.0 | 0.0 |
| metricsUp | 59 | 1.0 | 1.0 |
| oldestSeconds | 59 | 0.0 | 0.0 |
| parserCpuPercent | 9 | 139.33 | 147.1 |
| parserFree | 59 | 0.0 | 2.0 |
| parserMemoryMiB | 9 | 98.05 | 108.3 |
| poolActive | 59 | 0.0 | 4.0 |
| poolMax | 59 | 4.0 | 4.0 |
| poolPending | 59 | 0.0 | 0.0 |
| postgresCpuPercent | 9 | 16.61 | 34.99 |
| postgresMemoryMiB | 9 | 133.5 | 139.8 |
| queue | 59 | 1.0 | 3.0 |
| worker0CpuPercent | 9 | 6.85 | 9.83 |
| worker0MemoryMiB | 9 | 162.5 | 163.6 |
| worker1CpuPercent | 9 | 6.55 | 12.67 |
| worker1MemoryMiB | 9 | 161.1 | 161.8 |

## 恢复时间

| 路径 | 毫秒 |
|---|---:|
| parserRestartToSearchMs | 3356.516 |
| poolUnlockToSuccessMs | 15.903 |
| databaseRestartToReadMs | 8017.983 |
| databaseRestartToRunMs | 8269.93 |
| takeoverExpiryToStartMs | 40.409 |
| takeoverKillToSuccessMs | 6176.832 |

## 本地 SLO 参考

异步受理含回环网络，调度从数据库就绪到首次领取。接管只测一次，流式转发未测。
本地观察不代表生产分位数或容量承诺。

| 路径 | 实测 ms | 设计参考 ms |
|---|---:|---:|
| accept | 22.866 | 150 |
| dispatch | 58.947 | 100 |
| takeover | 40.409 | 10000 |
