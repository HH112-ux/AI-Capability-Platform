# RC1 隔离稳定性测量

本地演练结果 **PASS**。仅使用合成负载，生产准入保持 **NO-GO**。

候选提交 `6ad0dda2cbac7818660fb604e23c6e4ca0552e02`，镜像 ID `sha256:034d26ddf87d5a789acea3f48d356b57388c4a412b1da1441449cb4c29dae809`。
测试持续负载计划 60 秒，Run 客户端 4 个。
完整数据见 [stability.json](stability.json)，SHA-256 为 `bbee069ddc3ab0ef1579ba371f8eb221e214cdc7ba846c4a0c822dc34f8225cf`。

| 请求 | 次数 | 错误率 | 成功数/秒 | P50 ms | P95 ms | P99 ms |
|---|---:|---:|---:|---:|---:|---:|
| catalog | 545 | 0.00% | 9.05 | 4.654 | 15.691 | 39.553 |
| accept | 1077 | 0.00% | 17.884 | 9.209 | 28.363 | 93.954 |
| completion | 1077 | 0.00% | 17.884 | 219.13 | 244.364 | 322.12 |
| endToEnd | 1077 | 0.00% | 17.884 | 228.442 | 269.55 | 366.01 |
| search | 532 | 0.00% | 8.834 | 5.921 | 26.036 | 79.445 |
| answer | 532 | 0.00% | 8.834 | 5.909 | 33.449 | 69.57 |
| upload | 397 | 0.00% | 6.592 | 287.441 | 465.416 | 591.652 |

## 持续负载资源采样

| 指标 | 样本数 | P50 | 最大值 |
|---|---:|---:|---:|
| activeWorkers | 117 | 2.0 | 2.0 |
| apiCpuPercent | 30 | 16.78 | 39.83 |
| apiMemoryMiB | 30 | 208.5 | 209.1 |
| expiredLeases | 117 | 0.0 | 0.0 |
| metricsUp | 117 | 1.0 | 1.0 |
| oldestSeconds | 117 | 0.0 | 0.0 |
| parserCpuPercent | 30 | 135.73 | 144.09 |
| parserFree | 117 | 0.0 | 2.0 |
| parserMemoryMiB | 30 | 101.3 | 118.0 |
| poolActive | 117 | 0.0 | 4.0 |
| poolMax | 117 | 4.0 | 4.0 |
| poolPending | 117 | 0.0 | 4.0 |
| postgresCpuPercent | 30 | 16.27 | 35.32 |
| postgresMemoryMiB | 30 | 128.2 | 135.0 |
| queue | 117 | 0.0 | 3.0 |
| worker0CpuPercent | 30 | 6.84 | 13.76 |
| worker0MemoryMiB | 30 | 161.8 | 162.7 |
| worker1CpuPercent | 30 | 6.54 | 15.14 |
| worker1MemoryMiB | 30 | 160.9 | 161.6 |

## 本地 SLO 参考

异步受理含回环网络，调度从数据库就绪到首次领取。接管只测一次，流式转发未测。
本地观察不代表生产分位数或容量承诺。

| 路径 | 实测 ms | 设计参考 ms |
|---|---:|---:|
| accept | 28.363 | 150 |
| dispatch | 60.497 | 100 |
| takeover | 17.528 | 10000 |
