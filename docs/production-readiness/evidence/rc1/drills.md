# RC1 统一候选隔离演练摘要

本摘要记录 `codex/v0.3-candidate` 提交 `6ad0dda2cbac7818660fb604e23c6e4ca0552e02` 与镜像 `ai-capability-platform:0.3.0-rc1-6ad0dda` 在 2026-12-22 UTC 的本地隔离复验结果。完整机器可读记录见 [verification-summary.json](verification-summary.json)。这些结果只覆盖本地隔离环境和合成输入，生产准入保持 **NO-GO**。

| 演练 | 命令或报告 | 结果 |
|---|---|---|
| Maven 全量验收 | `./mvnw -B -ntp clean verify` | 145 项通过，0 失败，0 错误，0 跳过 |
| Python 契约测试 | `python3 -B -m unittest discover -s dev -p 'test_*.py'` | 20 项通过 |
| Compose 配置 | `python3 -B dev/check-compose-config.py` | 基础、parser、parser-apparmor、clamd、clamd-container 五种组合通过，API 与 Worker 均收到模型、费率、并发与扫描配置 |
| 解析隔离 | `python3 -B dev/check-parser.py <image>` | 损坏 PDF 无写入，停机返回 503，健康保持，恢复后可检索 |
| 文件加固 | `python3 -B dev/check-file-hardening.py --image <image> --apparmor-profile ai-capability-platform-parser` | seccomp 拒绝 AF_INET，AppArmor 4.0.1 拒绝白名单外执行，压缩炸弹与资源耗尽 fail-closed，槽位与停机恢复通过，profile 已卸载 |
| 真实 clamd | `python3 -B dev/check-clamd.py --image <image> --clamd-image ai-capability-platform-clamd:rc1-fresh` | ClamAV 1.5.5、特征库 28218 拒绝 EICAR，干净文件入库，停机返回 503 且无部分写入，恢复与扫描指标通过 |
| 过期特征库负向复验 | `python3 -B dev/check-clamd.py --image ai-capability-platform:0.3.0-rc1-6ad0dda --clamd-image ai-capability-platform-clamd:local --expect-expired` | 统一候选镜像复用已过期特征库 28210。日库年龄 764928 秒，干净文件返回 503 `FILE_SCAN_UNAVAILABLE`，文档、文件对象和片段计数均为 0，过期拒绝计数为 1 |
| 特征库更新失败保护 | `docker build --no-cache --network=none --platform linux/amd64 --build-arg CLAMD_IMAGE=ai-capability-platform-clamd:rc1-fresh -f ops/security/clamd/refresh.Dockerfile -t rc1-refresh-denied-check:local ops/security/clamd` | `freshclam` 因无法解析更新域名在 11 秒后以退出码 11 失败，未产出失败标签，原有扫描镜像与统一候选镜像摘要保持不变 |
| Worker 排空 | `python3 -B dev/check-graceful-shutdown.py <image> python:3.12-slim` | SIGTERM 后 15.3 秒完成在途任务，退出码 143，租约继续续期，排队任务停机期间未领取，重启后仅执行一次 |
| 逻辑恢复 | `python3 -B dev/check-backup-restore.py --image <image>` | 222287 字节归档恢复至新库，V1 至 V15、所有权、ACL、文件、向量和检索一致，V15 恢复库撤权返回 403，V14 指标恢复为 1 |
| 定时备份 | `python3 -B dev/check-backup-automation.py` | 加密归档、异地上传器握手、失败保留本地对象、仅成功移交后清理过期对象，新库恢复通过 |
| WAL/PITR | `python3 -B dev/check-pitr.py --image platform-pgvector:18.6` | 基础备份 50284 KiB 用时 0.34 秒，提升 0.68 秒，8 个 WAL 文件共 114696 KiB，pgvector 0.8.4、HNSW、近邻、文件哈希、ACL 与恢复点前撤权保留 |
| 持续负载与故障注入 | `python3 -B dev/check-stability.py --image <image> --seconds 60 --clients 4` | 全部请求零错误，受理 P95 28.363 ms，调度 P95 60.497 ms，接管 17.528 ms，幂等、429/超时/fallback、解析器、连接池、数据库中断和 SIGKILL 接管通过，资源已清理。详见 [stability.md](stability/stability.md) |
| Prometheus 与 Alertmanager | `python3 -B dev/check-alert-routing.py` | Prometheus 2.55.1 校验 25 条规则，隔离 Alertmanager 0.27.0 将数据库连接超时路由到 critical、解析拒绝路由到 warning，未向真实值班渠道发送消息 |
| 镜像 SBOM | `./scripts/generate-image-sbom.sh --check <image>` | 247 个组件，246 个已声明许可证，0 个未知，1 个不适用，逐字节复现 |
| 新鲜漏洞扫描 | `./scripts/generate-image-vulnerability-report.sh <image>` | Trivy 0.76.2，漏洞库更新于 2026-12-22T01:12:17Z，0 CRITICAL、0 HIGH、43 MEDIUM、5 LOW，无上游修复版本，门禁 PASS |
| 摘要与签名 | `python3 -B dev/check-signature.py --image <image> --output-dir ...` | 本地回环注册表不可变摘要推送成功，Cosign v3.1.7 签名、正反向验签、subject 与 bundle 摘要核对通过，临时密钥与资源已清理 |

## 集成修复说明

统一复验期间关闭了两个问题。其一是两种 clamd Compose 覆盖文件把特征库时效环境变量误写为 `PLATFORM_KNOWLEDGE_SCAN_MAXIMUMSIGNATUREAGE`，导致外部配置无法传入 API 与 Worker，现已在 Compose、应用配置和契约测试中修正。其二是停机演练脚本使用了 Spring 不会绑定的连续拼写租约变量，已改为 `PLATFORM_RUNTIME_LEASE_DURATION` 与 `PLATFORM_RUNTIME_LEASE_RENEW_INTERVAL`，并在演练中断言 Worker 实际采用短租约。

## 环境边界

演练使用 Colima Linux `arm64` 虚拟机、2 CPU、约 3.8 GiB 内存、Docker `29.5.2` 与内核 `6.8.0-117-generic`。容器的 `AppArmor` 验证使用虚拟机内核加载的 `AppArmor 4.0.1` profile，演练后已卸载。数据库恢复与 PITR 使用隔离 PostgreSQL 18.6 与 pgvector 0.8.4。应用镜像为 Linux `arm64` 本地构建，未推送生产注册表。

本地 60 秒测量不能证明目标生产规格容量。真实目标 IdP、授权标注语料、真实账单、目标环境长稳与容量、真实告警值班路由、异地存储与密钥托管、目标内核组合和正式发布授权均未完成。
