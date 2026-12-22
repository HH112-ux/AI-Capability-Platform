# RC1 隔离稳定性测量

本地演练结果 **PASS**。仅使用合成负载，生产准入保持 **NO-GO**。

候选提交 `f1e6a74e58fab4fd656cb2dddf7ffcca9a8c1f01`，镜像 ID `sha256:2450a061bdb5c22f38aa20cdb50e74f8cb897dc51fec5d048eebc2012f10d0da`。
测试持续负载计划 7 秒，Run 客户端 4 个。
完整数据见 [stability.json](stability.json)，SHA-256 为 `7c3ca48e35fd41580e8976ba818bd5b100e71f082e145da88d29f19cdb321ec1`。

| 请求 | 次数 | 错误率 | 成功数/秒 | P50 ms | P95 ms | P99 ms |
|---|---:|---:|---:|---:|---:|---:|
| catalog | 62 | 0.00% | 8.568 | 6.506 | 40.754 | 90.058 |
| accept | 113 | 0.00% | 15.617 | 15.432 | 75.232 | 114.291 |
| completion | 113 | 0.00% | 15.617 | 224.787 | 310.733 | 524.553 |
| endToEnd | 113 | 0.00% | 15.617 | 241.234 | 334.613 | 573.212 |
| search | 56 | 0.00% | 7.739 | 9.041 | 100.211 | 163.56 |
| answer | 57 | 0.00% | 7.877 | 8.85 | 69.671 | 158.855 |
| upload | 38 | 0.00% | 5.252 | 340.544 | 603.904 | 810.651 |

## 持续负载资源采样

| 指标 | 样本数 | P50 | 最大值 |
|---|---:|---:|---:|
| activeWorkers | 14 | 2.0 | 2.0 |
| apiCpuPercent | 4 | 22.97 | 34.84 |
| apiMemoryMiB | 4 | 196.1 | 197.5 |
| expiredLeases | 14 | 0.0 | 0.0 |
| metricsUp | 14 | 1.0 | 1.0 |
| oldestSeconds | 14 | 0.0 | 0.0 |
| parserCpuPercent | 4 | 101.37 | 123.07 |
| parserFree | 14 | 0.0 | 2.0 |
| parserMemoryMiB | 4 | 81.78 | 111.0 |
| poolActive | 14 | 0.0 | 2.0 |
| poolMax | 14 | 4.0 | 4.0 |
| poolPending | 14 | 0.0 | 0.0 |
| postgresCpuPercent | 4 | 14.37 | 29.12 |
| postgresMemoryMiB | 4 | 107.6 | 114.5 |
| queue | 14 | 0.0 | 1.0 |
| worker0CpuPercent | 4 | 9.13 | 10.53 |
| worker0MemoryMiB | 4 | 159.9 | 160.7 |
| worker1CpuPercent | 4 | 6.69 | 19.59 |
| worker1MemoryMiB | 4 | 160.3 | 160.8 |

## 本地 SLO 参考

异步受理含回环网络，调度从数据库就绪到首次领取。接管只测一次，流式转发未测。
本地观察不代表生产分位数或容量承诺。

| 路径 | 实测 ms | 设计参考 ms |
|---|---:|---:|
| accept | 75.232 | 150 |
| dispatch | 60.631 | 100 |
| takeover | 28.282 | 10000 |
