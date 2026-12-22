# RC2 统一集成候选隔离演练摘要

本摘要记录 `codex/v0.3-rc2-integration` 在 RC2 统一候选镜像 `ai-capability-platform:0.3.0-rc2-e69e052` 上重跑的本地隔离演练结果。被测应用代码提交为 `e69e052df24dd71ab69b1772ff5bf20c92c6031a`，镜像 ID 与单平台 manifest digest 为 `sha256:a9d83141b97e8b067679079540fb5ab305979e1a6676830f2ddf7195492d1708`，架构 `arm64`。演练脚本与证据整理提交为 `d883e75`（仅 `dev/check-stability.py` 与 `dev/test_check_stability.py` 变更，不改变应用制品）。这些结果只覆盖本地隔离环境和合成输入，不替代 P1 至 P8 目标环境验收，生产准入保持 **NO-GO**。

## 演练结果

| 演练 | 命令 | 结果 |
|---|---|---|
| Maven 全量验收 | `./mvnw -B -ntp clean verify` | 152 项通过，0 失败、0 错误、0 跳过，耗时 45.656 秒 |
| Python 契约测试 | `python3 -B -m unittest discover -s dev -p 'test_*.py'` | 81 项通过（新增迁移版本动态断言测试） |
| Compose 配置 | `python3 -B dev/check-compose-config.py` | 基础、parser、parser-apparmor、clamd、clamd-container 五种组合通过 |
| Prometheus 规则与 Alertmanager 路由 | `python3 -B dev/check-alert-routing.py` | Prometheus 2.55.1 校验 42 条规则成功；隔离 Alertmanager 0.27.0 将数据库连接超时路由至 `/critical`、解析拒绝路由至 `/warning`，未向真实值班渠道发送消息 |
| 解析隔离 | `python3 -B dev/check-parser.py ai-capability-platform:0.3.0-rc2-e69e052` | 损坏 PDF 无写入，解析器停机返回 503，API 健康保持，恢复后可检索 |
| 文件加固 | `python3 -B dev/check-file-hardening.py --image ai-capability-platform:0.3.0-rc2-e69e052 --apparmor-profile ai-capability-platform-parser` | 解析器非 root、只读根文件系统、丢弃全部能力、禁提权、无网络、2 CPU、1024 MiB、128 PIDs、noexec/nosuid/nodev tmpfs；自定义 seccomp 拒绝 AF_INET，内核 AppArmor 拒绝白名单外执行；Markdown/DOCX/PDF 解析成功；zip bomb、2049 条目 DOCX 与超长文本返回 413 且无部分写入、API 健康保持；并发突发 1 次成功与 7 次 `PARSER_BUSY`，无槽位泄漏；停机与重启保持 fail-closed。演练后 AppArmor profile 已卸载（`aa-status` 中计数 0） |
| 真实 clamd 正向 | `python3 -B dev/check-clamd.py --image ai-capability-platform:0.3.0-rc2-e69e052 --clamd-image ai-capability-platform-clamd:rc1-fresh` | ClamAV 1.5.5，特征库 28218（日库构建于 `2026-12-21T06:25:47Z`，演练时年龄 78456 秒，低于 72 小时门槛）拒绝 EICAR；干净文件入库；停机返回 503 且无部分写入，恢复与扫描指标导出通过；clamd 容器非 root、只读、cap-drop ALL、no-new-privileges、network=none、2 CPU、1536 MiB、256 PIDs、noexec/nosuid/nodev tmpfs，可用槽位 2 |
| 过期特征库负向 | `python3 -B dev/check-clamd.py --image ai-capability-platform:0.3.0-rc2-e69e052 --clamd-image ai-capability-platform-clamd:local --expect-expired` | 日库版本 28210 构建于 `2026-12-13T06:26:32Z`，演练时年龄 769703 秒；干净上传返回 503 且零写入 |
| Worker 排空 | `python3 -B dev/check-graceful-shutdown.py ai-capability-platform:0.3.0-rc2-e69e052 python:3.12-slim` | 在途 Run 于 SIGTERM 后 15.3 秒完成，退出码 143；排空期间租约从 1797913076.452 续期至 1797913078.448；排队 Run 在排空期间保持未领取，新 Worker 启动后仅执行一次 |
| 逻辑备份恢复 | `python3 -B dev/check-backup-restore.py --image ai-capability-platform:0.3.0-rc2-e69e052` | 自定义归档 223913 字节（3 条向量）经 `pg_restore` 校验；源库后续变更仅存在于源库；新库恢复 Flyway V1–V16、所有权与 ACL；恢复后 API 导出 V14 指标；V13/V14 数据保留；V15 撤权恢复库返回 403、源库返回 200；V16 IDP 事件元数据（`event_id`、`source_sequence`、`event_fingerprint`）、唯一索引 `platform_subject_access_idp_event`、有效决定索引 `platform_subject_access_effective` 与 3 条事件约束均保留；审计、RLS、运行角色授权、原件、索引代次与检索一致；临时资源已清理 |
| 定时备份与异地移交 | `python3 -B dev/check-backup-automation.py` | OpenPGP 加密备份、异地上传握手与解密恢复通过；上传失败保留本地对象并跳过清理；过期对象仅在成功移交后清理；无明文归档或数据库口令泄露 |
| WAL/PITR | `python3 -B dev/check-pitr.py --image platform-pgvector:18.6` | 基础备份 50356 KiB 用时 0.36 秒，恢复提升 0.69 秒；WAL 归档推进至 `000000010000000000000007`（8 个文件，114696 KiB）；恢复点前 V1–V16 历史、V14 Worker 聚合、V15 撤权与 V16 IDP 事件元数据（`event_id`、`source_sequence`、`event_fingerprint`）、索引与约束保留，恢复点后写入被排除；`archive-wal.sh` 原子提交、幂等重试、拒绝覆盖与缺失异地上传器 fail-closed；pgvector 0.8.4、HNSW、近邻、文件字节/哈希与 ACL 恢复一致 |
| 持续负载与故障注入 | `python3 -B dev/check-stability.py --image ai-capability-platform:0.3.0-rc2-e69e052 --seconds 60 --clients 4 --output-dir ...` | PASS，全部请求零错误；详见下文与 [stability.json](stability/stability.json) |
| 分档负载与故障注入 | `python3 -B dev/check-stability.py --image ai-capability-platform:0.3.0-rc2-e69e052 --stages 2:15,4:15,6:15 --output-dir ...` | PASS，三档均零错误；详见下文与 [stability.json](stability-staged/stability.json) |
| 本地摘要与签名 | `python3 -B dev/check-signature.py --image ai-capability-platform:0.3.0-rc2-e69e052 --output-dir ...` | 回环注册表 manifest digest 与本地镜像 ID 一致；Cosign v3.1.7 正向验签退出 0、错误公钥退出 1；subject 与 bundle 摘要匹配；详见 [rc2-signature.md](../../rc2-signature.md) |

## 持续负载实测（60 秒、4 客户端）

报告时间 `2026-12-22T04:22:15Z` 至 `2026-12-22T04:24:09Z`，环境为 Colima Linux `arm64`、2 CPU、4095643648 字节内存、PostgreSQL 18.6、合成模型与本地向量桩。驱动脚本 SHA-256 为 `e2f7f7b3d2809e03211e073f65b84b225ce3e46c06caf6ec4e595916741edd3b`。

| 指标 | 本地实测 |
|---|---|
| 请求与错误 | catalog 550、accept 1108、completion 1108、endToEnd 1108、search 539、answer 539、upload 409，全部零错误 |
| 延迟 | accept P95 22.866 ms、P99 43.933 ms；completion P95 233.234 ms；endToEnd P95 256.124 ms；upload P95 385.474 ms；search P95 21.543 ms；answer P95 21.335 ms |
| 调度与接管 | dispatch P95 58.947 ms；SIGKILL 后租约到期到第二轮启动 40.409 ms，kill 到成功 6176.832 ms；已发出调用保持 `EXTERNAL_OUTCOME_UNKNOWN` 且仅对账 1 次；PREPARED 任务由幸存 Worker 接管 1 次 |
| 故障注入 | 六路同幂等键仅生成 1 个 Run、1 次供应商调用、1 次预留与 1 次结算，同键改输入返回 409；模型先 429（重试延迟 1025.671 ms）再超时（timeoutToFallback 8223.64 ms），备用成功且后续主模型成功；解析器停机上传 503 且零部分写入，restartToSearch 3356.516 ms；连接池 active 4、pending 7、timeouts 8，解锁到成功 15.903 ms；数据库中断返回 500，`platform_work_metrics_up` 由 0 转 1，恢复 Worker 2 个，restartToRead 8017.983 ms、restartToRun 8269.93 ms |
| 资源 | API CPU 最大 32.29%、内存最大 210.2 MiB；Worker CPU 最大 9.83% 与 12.67%；PostgreSQL CPU 最大 34.99%；解析器 CPU 最大 147.1%、内存最大 112.0 MiB；expiredLeases 与 oldestSeconds 采样最大 0 |
| 清理 | `cleanedUp: true`，无遗留容器、网络或卷 |

报告文件 SHA-256：`stability.json` `e457425f30b239bbf6f00e8640939eef744ed5ab7e22f265f8d4bd52c5b8937c`，`stability.md` `2072d0d38e54ec2d2e60faf54a06b6ec76cc3fcff8d384112c91e8e5a740c9c2`。

## 分档负载实测（2/4/6 客户端各 15 秒）

报告时间 `2026-12-22T04:24:11Z` 至 `2026-12-22T04:25:39Z`。总体 accept 792 次零错误，P95 25.412 ms；dispatch P95 89.689 ms。六条恢复时间：parserRestartToSearch 3387.394 ms、poolUnlockToSuccess 15.086 ms、databaseRestartToRead 547.21 ms、databaseRestartToRun 1148.848 ms、takeoverExpiryToStart 36.861 ms、takeoverKillToSuccess 6127.477 ms。全部故障注入与资源清理通过。

| 阶段 | 客户端 | 秒 | accept 次数 | accept P95 ms | accept P99 ms | completion P95 ms | upload 次数 | upload P95 ms | 队列采样最大 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 2 | 15 | 143 | 34.946 | 54.626 | 241.455 | 111 | 353.122 | 2 |
| 2 | 4 | 15 | 281 | 21.631 | 37.849 | 232.087 | 105 | 360.539 | 1 |
| 3 | 6 | 15 | 368 | 24.708 | 54.649 | 328.551 | 98 | 420.07 | 4 |

报告文件 SHA-256：`stability.json` `b3c02480d1730c8b5fbc8bbd32d3df92f236408c2181b61a3c6ac33ce459865b`，`stability.md` `b3f1510c7ef1e1474bc8597a4eddfabe5c8bfd20c45ae6560b62a319a7ffdbaa`。SLO 参考比较为 accept 25.412/150 ms、dispatch 89.689/100 ms、takeover 36.861/10000 ms，均仅本地参考；流式转发未测。

## 集成复验发现与修复

- `dev/check-stability.py` 启动阶段原硬编码断言 `flyway_schema_history` 最高版本为 15。RC2 合并 `codex/v0.3-idp-sync` 新增 V16 后，首次复跑在 `startup/flyway` 失败并完成资源清理。已在提交 `d883e75` 改为动态读取 `src/main/resources/db/migration/V*__*.sql`，校验版本连续并断言数据库已应用到最高版本；新增契约测试，`dev/test_check_stability.py` 与该脚本合计 12 项通过。修复后 60 秒、4 客户端与分档演练均通过。
- 报告生成器遗留的标题“RC1 隔离稳定性测量”同步改为“候选镜像隔离稳定性测量”。应用代码与镜像未因该修复变化，仍为 `e69e052` / `sha256:a9d83141b97e8b067679079540fb5ab305979e1a6676830f2ddf7195492d1708`。

## 环境边界

演练使用 Colima Linux `arm64` 虚拟机、2 CPU、4095643648 字节内存。AppArmor 验证使用虚拟机内核加载的 `ai-capability-platform-parser` profile，演练后已卸载并删除 `/etc/apparmor.d` 对应文件。依赖 `./dev/init-database.sh` 绑定挂载的演练需在 Colima 共享的主目录路径下执行；若演练工作树位于未共享的临时目录，该文件会以空目录挂载，导致迁移角色缺失。数据库恢复与 PITR 使用隔离 PostgreSQL 18.6 与 pgvector 0.8.4。应用镜像为本地 `arm64` 构建，未推送生产注册表。

本地短时测量不能证明目标生产规格容量、长稳、真实 SSE 分位数或容量拐点。真实目标 IdP、授权标注语料、真实账单、目标监控值班、异地存储与密钥托管、目标内核组合、正式签名与发布授权均未完成，P1 至 P8 保持 **NO-GO**。
