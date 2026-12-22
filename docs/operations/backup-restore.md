# 备份与恢复手册

本文规定 AI Capability Platform 的 PostgreSQL 加密定时备份、WAL/PITR、隔离恢复演练和事故恢复流程。平台持久事实均在一个 PostgreSQL 数据库中，包括发布与绑定、Run 与租约、预算账本、审批、工作流、审计、文档修订与 ACL、文件原件、解析片段和向量。数据库之外没有独立对象存储需要同步备份。

## RC1 异地切换验收

1. 源端与异地区域使用独立账号、受控角色和不可变保留策略。归档角色仅上传，恢复角色只读并经双人批准申请解密。以经批准的 KMS 密钥加密基础备份、WAL、快照、对象副本及暂存卷。逻辑归档使用的 OpenPGP 私钥另行托管，密钥轮换后演练旧备份解密。不得把凭据、解密材料或原件附入报告。
2. 每次复制记录对象版本、大小、校验和、WAL 序号和时间线。隔离源端访问，仅从异地副本恢复，核对首个基础备份到目标 LSN 的归档连续性。模拟 KMS 拒绝、缺段及错误校验和，均须停止提升和切流。上传器成功回执仍需异地读取复核。
3. 演练前批准 RPO、RTO 和业务恢复标准，持续写入带 UTC 时间的合成标记。记录故障时刻、源端最后确认提交、恢复端最后连续确认的提交及读写恢复时刻。按故障时刻减最后可恢复标记时间报告 RPO 观测上界并注明标记间隔，按恢复业务读写并通过权限复核的时刻减故障时刻计算 RTO。缺失标记、时钟不可比或超过批准阈值均不得放行。
4. 切换前隔离原主库写入口并停止旧 Worker。恢复时对照权威身份系统补齐恢复点之后的撤权，核对追加式 V15 访问决定、审计、强制行级安全和运行角色权限。验证撤权主体 403、合法对照主体 200，确认 V14 旧心跳不会被当作当前活跃 Worker，复核未决外部调用和预算后逐步开放新流量。身份对账未完成须保持入口关闭。
5. 回切前重新同步切换后的写入，核对撤权和账本并再次隔离旧写端。禁止直接接回落后的原库或部署忽略 V15 的旧程序。归档证据绑定提交、镜像摘要、区域代号、恢复点、实际数据损失、实测 RPO/RTO、复核人与结论。当前隔离库小规模恢复耗时不能推定生产目标。

逻辑恢复脚本先运行至 V13，写入知识空间，再升级 V14 并保留心跳。V15 通过 API 撤权，备份后仅源库追加恢复决定，再比较两端权限和审计。PITR 验证恢复点前的撤权存在、恢复点后的重新授权未进入恢复库，并复核迁移校验和、Worker 聚合、向量与 HNSW 近邻。

## 数据与恢复边界

| 内容 | 是否包含在备份 | 恢复注意 |
|---|---|---|
| Flyway 结构、约束、索引、RLS 和函数 | 逻辑备份与基础备份均包含 | 目标数据库主版本需与源库一致 |
| 应用表数据、文件原件 `bytea`、片段、向量、ACL | 是 | 使用应用 API 与数据库记录交叉核对 |
| 数据库角色、口令和集群配置 | 否 | 在目标实例或恢复集群预置 `ai_platform_owner`、`platform_runtime` 和 `platform_migrator` |
| pgvector 扩展 | 取决于安装位置 | 目标与恢复实例必须提供兼容版本，并在恢复后核对 HNSW 索引与近邻查询 |
| 模型、IdP、工具和外部服务状态 | 否 | 外部调用和副作用由各自权威系统核对 |
| 备份频率、异地副本、加密密钥与保留期 | 由部署方批准并配置 | 仓库提供执行脚本和 systemd 定时器，目标环境仍需完成密钥托管、异地上传器和 RPO/RTO 验收 |

`pg_dump` 生成一致的逻辑快照，基础备份与连续 WAL 用于缩小数据丢失窗口。备份之后完成的外部模型调用、工具调用、审批和通知可能不在恢复后的账本或运行记录中。恢复后不得自动重放可能已经外发的动作。

## 角色与凭据准备

`pg_dump` 不导出集群角色和口令。恢复到新 PostgreSQL 实例时，部署流程需要先创建数据库和三个独立角色，并注入随机口令。本地参考实现见 [dev/init-database.sh](../../dev/init-database.sh)。

生产备份和恢复应使用秘密管理器、systemd 凭据或容器内环境变量注入口令。不要把数据库口令放进 URL、Shell 历史、备份说明、工单或日志。运行账号只处理业务请求，迁移账号只执行 Flyway，恢复操作使用受控管理账号。包含备份解密能力的私钥必须由独立权限域保管，不与加密备份放在同一主机、存储账号或故障域。

## 加密定时逻辑备份

仓库提供的 [backup.sh](../../ops/backup/backup.sh) 执行以下流程：

1. 使用 custom 格式执行 `pg_dump`，并在加密前用 `pg_restore --list` 确认归档完整可读。
2. 使用受信任的 OpenPGP 公钥和 AES-256 加密归档，不生成未加密的最终备份对象。
3. 以 `0600` 权限写入加密对象、SHA-256 校验文件和元数据文件。
4. 调用部署方实现的 `BACKUP_UPLOADER`，将加密对象及两个校验边车文件移交异地。缺少上传器或任一上传失败时返回非零，不清理本地过期归档。
5. 仅在本次备份与异地移交成功后，按 `BACKUP_RETENTION_DAYS` 清理本地过期对象。建议至少保留 35 天，最终保留期由业务连续性要求批准。

`ops/backup/systemd/ai-capability-platform-backup.service` 和 `ai-capability-platform-backup.timer` 默认每日 01:15 UTC 运行，带最多 15 分钟随机延迟和错失后补跑。服务单元限制为备份账号、无能力集、只读系统路径和专用可写目录。生产优先使用 `BACKUP_SOURCE=host` 与独立备份角色的 `PGPASSFILE`。完整变量、上传器接口、systemd 安装与密钥托管约束见 [备份目录说明](../../ops/backup/README.md)。脚本不读取 `.env`，也不在标准输出或错误中打印数据库口令与密钥。

本地备份目录与异地对象存储应启用静态加密和访问审计。对象存储还应启用 TLS、版本控制、对象锁或不可变保留、最小权限写入身份和独立生命周期规则。上传器必须幂等，并在返回成功前确认远端对象与本地校验和一致。

`BACKUP_SOURCE=compose` 通过 Docker 套接字执行 `pg_dump`，适合隔离演练或临时 Compose 主机。生产部署授予普通服务账号 Docker 套接字访问会扩大权限边界，因此应由宿主备份角色直接连接 PostgreSQL。

## WAL 归档与时间点恢复

目标 PostgreSQL 18.6 集群应启用连续 WAL 归档，并使归档存储与主库处于独立故障域：

```ini
wal_level = replica
archive_mode = on
archive_timeout = 60
archive_command = '/opt/ai-capability-platform/ops/backup/archive-wal.sh %p %f'
```

仓库提供的 [archive-wal.sh](../../ops/backup/archive-wal.sh) 先把 WAL 校验并写入临时文件，再通过原子硬链接提交为 `0600` 对象，支持 WAL 段、时间线历史文件和备份历史标签文件。目标已存在且校验和一致时幂等成功，内容不一致时拒绝覆盖。脚本默认要求配置 `WAL_ARCHIVE_UPLOADER`，本地提交后调用上传器并在其返回 0 前确认异地域移交。任一阶段失败会返回非零，让 PostgreSQL 持续重试并保留 `pg_wal` 中的待归档段。脚本不会自动删除 WAL，也不会把存储密钥写入归档内容；异地域应同时启用版本控制和不可变保留策略。

`WAL_ARCHIVE_DIRECTORY` 由 PostgreSQL 服务进程通过受控环境注入。生产环境保持 `WAL_ARCHIVE_REQUIRE_OFFSITE=true`，上传器从秘密管理器读取存储凭据。`WAL_ARCHIVE_REQUIRE_OFFSITE=false` 只用于隔离演练或明确批准的单机恢复验证，不代表生产灾备已经满足异地要求。

运维监控至少采集 `pg_stat_archiver.archived_count`、`failed_count`、`last_archived_wal`、`last_archived_time` 和 `last_failed_wal`。告警阈值与 WAL 保留窗口必须和批准 RPO 一致，并且连续归档应覆盖最早可用基础备份之后的全部时间。

使用独立备份角色定期执行基础备份，并先写入受保护目录，再加密并移交异地：

```bash
pg_basebackup \
  -h primary.internal -p 5432 -U backup_basebackup \
  -D /secure-basebackup -Ft -z -X stream -c fast
```

时间点恢复应在新的隔离实例执行，不能直接覆盖故障现场：

1. 隔离流量并停止 API 与 Worker，记录故障时间、当前 WAL 位置和最后已知外部调用。
2. 选择早于故障时间且 WAL 连续完整的基础备份，并确认解密材料和校验和可用。
3. 在新 PostgreSQL 18.6 实例恢复基础备份，创建 `recovery.signal`，配置只读 `restore_command` 以及明确的 `recovery_target_time`、`recovery_target_lsn` 或 `recovery_target_name`。
4. 启动恢复实例直至提升为可写，确认 `pg_is_in_recovery()` 返回 `false`。比对目标点之前的数据存在、目标点之后的写入没有进入恢复库。
5. 若启用 pgvector，核对 `vector` 扩展版本、HNSW 索引定义、向量行数和实际近邻排序，再核对文件原件字节与 SHA-256、文档 ACL 和 Flyway 历史。
6. 启动单个隔离 API 验证健康、权限与检索后再批准连接切换。确认外部模型和工具副作用没有重复或遗漏前，不恢复 Worker 自动领取。

## 隔离恢复演练

每次发布前和至少每季度应在新网络中完成一次恢复演练。除脚本检查外，演练记录还应包含被测提交、镜像摘要、PostgreSQL 与 pgvector 版本、备份大小、WAL 数量、恢复耗时、校验结果、失败项和资源清理结果。

逻辑恢复演练需要在全新 PostgreSQL 实例创建角色并执行单事务恢复。

```bash
pg_restore \
  -U ai_platform_owner -d ai_platform \
  --exit-on-error --single-transaction /secure-backup/platform.dump
```

恢复后核对 Flyway V1 至 V15 的版本、校验和与成功状态，以及迁移账号拥有的表与函数数量、外键、RLS、强制 RLS、文档修订、ACL、文件原件哈希、片段、向量、账本、审批和运行记录。归档应包含 `platform_worker_heartbeats` 等关键表，以及 `platform_runtime_work_metrics()` 与 `platform_runtime_worker_metrics(integer)` 聚合函数。

使用恢复后的数据库启动一个 API 实例，验证 `/actuator/health/readiness`、文档列表、受限文档不可见、搜索、引用问答、文件下载字节与哈希、索引代次和向量路径，并确认 `/actuator/prometheus` 中 `platform_work_metrics_up` 为 1。比较源库与恢复库，确认备份后的删除或更新没有出现在恢复快照中。保存演练时间、归档大小、恢复耗时、校验结果、失败项和资源清理结果。

## 仓库演练脚本

| 脚本 | 验证内容 |
|---|---|
| [check-backup-restore.py](../../dev/check-backup-restore.py) | 构建或使用候选镜像，创建文档、ACL、文件原件和向量，执行 `pg_dump --format=custom`，核对当前迁移目录对应的 Flyway 历史与 V14 聚合函数，恢复到新实例并比较数据库与 API 读取、运行指标导出 |
| [check-backup-automation.py](../../dev/check-backup-automation.py) | 缺少异地上传器时 fail-closed；真实 `pg_dump`、OpenPGP AES-256、校验边车、离线上传器、过期清理；解密后在新 PostgreSQL 单事务恢复并核对 `bytea` |
| [check-pitr.py](../../dev/check-pitr.py) | 启动由 `archive-wal.sh` 归档 WAL 的 PostgreSQL 18.6 + pgvector，执行当前迁移目录对应的 Flyway 历史、真实 `pg_basebackup`、切换到指定恢复时间并提升；验证原子提交、幂等重试、拒绝覆盖、缺少上传器时失败保护，以及恢复点前后标记、pgvector 版本、HNSW 索引、近邻结果、文件哈希与 ACL |

示例命令：

```bash
python3 dev/check-backup-restore.py --image <候选镜像>
python3 dev/check-backup-automation.py
python3 dev/check-pitr.py --image <带 pgvector 的 PostgreSQL 18 镜像>
```

这些脚本使用随机项目名、随机数据库口令、临时 Docker 网络与卷，不读取 `.env`，也不调用真实模型或 IdP。演练结束会清理临时容器、网络、卷和脚本创建的资源。

## 事故恢复流程

1. **隔离流量。** 暂停 API 新请求，停止或缩容 Worker，记录停止时间、当时提交和告警。不要继续允许新的外部调用。
2. **保护现场。** 保留故障实例日志、容器状态、最近归档和审计信息。不要在原实例上直接覆盖数据。
3. **确定恢复点。** 结合连续 WAL、基础备份、逻辑备份和故障时间确定恢复目标，记录该时点到故障时刻的数据缺口。
4. **准备目标实例。** 配置 PostgreSQL 18.6、角色、权限、pgvector 与秘密。先校验归档与解密材料，不把生产流量直接指向未验证实例。
5. **恢复并核对。** 执行时间点恢复或逻辑恢复，核对数据库一致性、ACL、文件哈希、向量与 API 权限抽检。
6. **核对运行与外部副作用。** 检查 `ai_runs`、`ai_run_attempts`、`platform_workflow_runs`、`platform_tool_proposals`、`platform_outbox` 和预算账本。对 `PREPARED`、`SUBMITTED` 等未决尝试，先与上游回执对账，再决定是否重新调度。
7. **切换并观察。** 更新数据库连接秘密，先启动一个 API 实例完成健康和权限检查，再启动其余 API 与 Worker。观察错误率、连接池、队列和审批状态。
8. **记录结论。** 记录实际恢复时点、丢失数据、重复或漏记外部调用、恢复耗时、批准人和后续修复计划。

## 验证边界

分支内的隔离演练已经覆盖 PostgreSQL 18.6 逻辑备份、加密定时备份脚本、失败保护、异地上传器握手、过期清理、参考 WAL 归档脚本的原子提交与失败保护、时间点恢复、pgvector 0.8.4 扩展与 HNSW 索引恢复、文件哈希和 ACL。统一 RC1 候选 `6ad0dda` 与镜像 `034d26dd...` 已重新通过上述演练，并验证 V15 个人撤权在逻辑恢复与 PITR 恢复后仍然有效，源库备份后的重新授权不会进入恢复库。演练结果只对记录中的提交、镜像与本地环境有效，详见[RC1 统一候选报告](../production-readiness/rc1-candidate.md)、[工程进度](../progress.md)和[发布候选验收](../release-readiness.md)。

以下内容仍需在目标环境完成真实验收：

- 目标环境持续运行的归档命令、真实云端或异地对象存储上传器、密钥轮换和跨区域故障接管。
- 经业务批准的 RPO、RTO、备份保留期以及覆盖上述窗口的长稳演练。
- 百万级文档、向量和运行记录下的备份、WAL 归档与恢复耗时。
- 云托管 PostgreSQL 的自动快照、扩展安装、权限差异与受控恢复流程。
- 外部模型费用账本、工具调用和审批副作用在恢复时点的一致性对账。

相关文档：

- [备份目录说明](../../ops/backup/README.md)
- [发布与回滚](release-and-rollback.md)
- [监控、指标与告警](monitoring.md)
- [发布候选验收与 Go/No-Go](../release-readiness.md)
