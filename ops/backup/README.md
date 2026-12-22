# 备份、WAL/PITR 与异地保存

本目录提供生产备份的执行入口、systemd 定时器和恢复演练说明。平台全部持久事实位于 PostgreSQL，备份必须同时覆盖数据库结构、数据、文件原件、知识向量和审计记录。模型、IdP、工具和外部业务系统由各自权威来源负责，不能通过数据库备份恢复。

## 恢复目标与分层策略

生产环境应在批准 RPO、RTO、保留期和数据驻留地区后填写下表。仓库内脚本可以自动执行备份和演练，目标环境实测值仍需在目标基础设施上记录。

| 层级 | 内容 | 建议频率 | 恢复点与用途 |
|---|---|---|---|
| 连续 WAL 归档 | 已归档 WAL 与基础备份 | `archive_timeout=60` 秒，定期基础备份 | 降低数据丢失窗口，支持任意有效恢复点和时间点恢复 |
| 每日逻辑备份 | `pg_dump --format=custom` 加密归档 | 每日至少一次，发布前额外一次 | 防御逻辑损坏与误迁移，支持单事务恢复到新实例 |
| 异地副本 | 加密归档与 WAL 写入独立区域和独立存储账号 | 与本地生成同步 | 防御主机、区域和存储账号故障 |
| 恢复演练 | 在隔离网络新建 PostgreSQL 与 API | 至少每季度一次，发布前必须一次 | 验证密钥、归档完整性、pgvector 路径、ACL 和业务读取 |

建议基线为逻辑备份保留 35 天，异地对象存储启用版本控制、对象锁或不可变保留策略，WAL 保留期与可恢复时间窗口一致。最终数值由业务连续性要求批准。不能把备份文件和加密私钥放在同一存储账号、同一主机或同一故障域。

## 定时逻辑备份

[backup.sh](backup.sh) 执行以下步骤：

1. 以 custom 格式生成 `pg_dump` 归档，并在加密前用 `pg_restore --list` 验证归档可读。
2. 使用 OpenPGP 公钥和 AES-256 加密归档，缺省拒绝未加密输出。
3. 将加密对象、SHA-256 校验文件和元数据以 `0600` 权限落到受保护目录。
4. 通过外部上传器将加密对象、SHA-256 校验文件和元数据复制到异地存储。默认要求配置上传器，任一上传失败时返回非零并由调度器告警。
5. 仅在本地落盘与异地移交成功后，按 `BACKUP_RETENTION_DAYS` 清理本地过期对象。

### 环境变量与秘密注入

脚本不读取 `.env`，也不把口令或私钥作为命令行参数记录。生产环境通过 systemd `EnvironmentFile=`、`LoadCredential=` 包装器、容器秘密挂载或云密钥管理服务注入以下变量。使用环境文件时应限制为 `root:backup` 所有、`0640` 权限，文件内容不能提交到仓库。

| 变量 | 必需 | 说明 |
|---|---|---|
| `BACKUP_DIRECTORY` | 是 | 本地受保护目录，必须为绝对路径，例如 `/var/backups/ai-capability-platform` |
| `BACKUP_GPG_RECIPIENT` | 是 | 已导入且受信任的 OpenPGP 公钥指纹或密钥标识 |
| `BACKUP_SOURCE` | 否 | `host` 使用本机 `pg_dump`，`compose` 通过 Compose 的 `postgres` 服务执行，默认 `host` |
| `PGHOST`、`PGPORT`、`PGDATABASE`、`PGUSER`、`PGPASSFILE` | host 模式 | 使用 PostgreSQL 标准客户端环境，口令文件由 backup 账号持有并保持 `0600`。优先使用口令文件，避免把数据库口令直接放入环境变量 |
| `COMPOSE_PROJECT_NAME` | compose 模式 | Compose 项目名，默认 `ai-capability-platform` |
| `BACKUP_RETENTION_DAYS` | 否 | 本地加密归档保留天数，默认 35，仅接受正整数 |
| `BACKUP_REQUIRE_OFFSITE` | 否 | 默认 `true`，要求配置 `BACKUP_UPLOADER` |
| `BACKUP_UPLOADER` | 默认必需 | 可执行上传器，依次对加密对象、`.sha256` 与 `.meta` 调用；参数为文件绝对路径、对象名、`BACKUP_OFFSITE_TARGET` |
| `BACKUP_OFFSITE_TARGET` | 否 | 传给上传器的目标桶、仓库或区域别名，不包含秘密 |
| `GNUPGHOME` | 否 | 受控公钥环目录，只包含加密公钥并授予备份账号读写权限。解密私钥不得位于备份主机或同一故障域 |

脚本强制执行 `umask 077`，明文归档只在同目录临时工作区短暂存在并由退出清理。部署时应把 `BACKUP_DIRECTORY` 放在启用静态加密和访问审计的磁盘，并把数据目录所在文件系统纳入主机级加密和密钥托管。云对象存储需要服务端加密、TLS、最小权限写入身份和独立生命周期规则。

`BACKUP_SOURCE=compose` 适合隔离演练或临时 Compose 主机。生产主机优先使用 `host` 模式并配置独立备份角色和 `PGPASSFILE`。授予备份账号访问 Docker 套接字等同于授予主机 root 级控制能力，因此不应把 systemd 服务和 Docker 套接字直接组合到低权限备份账号。

上传器由部署方实现，不在仓库保存任何云访问密钥。例如以下包装脚本可以由秘密注入配置 `rclone` 远程端，然后调用加密对象上传并核对远端哈希：

```bash
#!/usr/bin/env bash
set -Eeuo pipefail
encrypted_file="$1"
object_name="$2"
target="${3:?BACKUP_OFFSITE_TARGET is required}"
rclone copyto --checksum "$encrypted_file" "$target/$object_name"
rclone check --one-way "$encrypted_file" "$target/$object_name"
```

上传器必须具有幂等语义。上传失败时保留本地加密对象，重试不应覆盖较早的同名不可变版本。对象名包含 UTC 时间和进程号，同一秒并发运行也不会冲突。

### systemd 安装

[systemd/ai-capability-platform-backup.service](systemd/ai-capability-platform-backup.service) 与 [systemd/ai-capability-platform-backup.timer](systemd/ai-capability-platform-backup.timer) 提供每日 01:15 UTC 执行、最多 15 分钟随机延迟和补跑能力。示例假定代码位于 `/opt/ai-capability-platform`，备份账号为 `backup`，环境文件为 `/etc/ai-capability-platform/backup.env`，公钥环位于 `/var/lib/ai-capability-platform/backup-gnupg`。单元文件启用只读系统保护、私有临时目录、无能力集和仅允许写入备份目录与公钥环路径。

```bash
sudo install -d -m 750 -o root -g backup /etc/ai-capability-platform
sudo install -d -m 700 -o backup -g backup /var/lib/ai-capability-platform/backup-gnupg
sudo install -d -m 700 -o backup -g backup /var/backups/ai-capability-platform
sudo install -m 640 -o root -g backup backup.env /etc/ai-capability-platform/backup.env
sudo install -m 600 -o backup -g backup pgpass /etc/ai-capability-platform/pgpass
sudo install -m 644 ops/backup/systemd/ai-capability-platform-backup.service /etc/systemd/system/
sudo install -m 644 ops/backup/systemd/ai-capability-platform-backup.timer /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now ai-capability-platform-backup.timer
sudo systemctl list-timers ai-capability-platform-backup.timer
sudo systemctl start ai-capability-platform-backup.service
sudo journalctl -u ai-capability-platform-backup.service
```

`backup.env` 推荐使用 `BACKUP_SOURCE=host`、`PGPASSFILE=/etc/ai-capability-platform/pgpass` 和显式公钥指纹。导入公钥时使用受控临时 `GNUPGHOME`，只把公钥环复制到服务账号目录，解密私钥由独立恢复环境保管。`pgpass` 格式为 `hostname:port:database:username:password`，只能包含最小权限备份角色，不得与恢复管理角色共用。

## 参考 WAL 归档脚本

[archive-wal.sh](archive-wal.sh) 提供 PostgreSQL `archive_command` 的 fail-closed 参考实现。脚本接收 `%p %f`，要求源 WAL 为常规非空文件，并把内容复制到归档目录内的临时文件。校验和一致后通过硬链接原子提交 `0600` 目标，再执行同步和可选异地上传。目标已存在且内容一致时幂等成功，内容不一致时返回非零，绝不覆盖既有 WAL。本脚本按不可变语义使用对象，生产异地域可同时启用版本控制与对象锁。本地提交成功但异地上传失败时保留本地对象并返回非零，让 PostgreSQL 持续重试。

| 变量 | 必需 | 说明 |
|---|---|---|
| `WAL_ARCHIVE_DIRECTORY` | 是 | 本地 WAL 归档目录绝对路径，由 PostgreSQL 服务账号独占写入 |
| `WAL_ARCHIVE_REQUIRE_OFFSITE` | 否 | 默认 `true`，要求配置异地上传器。仅隔离演练可显式设为 `false` |
| `WAL_ARCHIVE_UPLOADER` | 默认必需 | 可执行上传器的绝对路径，接收本地 WAL 路径、WAL 文件名和 `WAL_ARCHIVE_OFFSITE_TARGET` |
| `WAL_ARCHIVE_OFFSITE_TARGET` | 否 | 上传器使用的桶、仓库或区域别名，不包含秘密 |

上传器必须在返回 0 前确认远端持久化，并按 WAL 文件名保证幂等。目标已存在时必须核对远端校验和，一致则成功，不一致则失败。脚本不会自动删除本地 WAL，归档保留期由目标存储生命周期和恢复窗口一致地批准，不能用清理脚本破坏连续 WAL 链。

## WAL 归档与时间点恢复

生产 PostgreSQL 需启用以下参数，并在变更后重启实例：

```ini
wal_level = replica
archive_mode = on
archive_timeout = 60
archive_command = '/opt/ai-capability-platform/ops/backup/archive-wal.sh %p %f'
```

PostgreSQL 服务进程需要继承 `WAL_ARCHIVE_DIRECTORY`、`WAL_ARCHIVE_REQUIRE_OFFSITE`、`WAL_ARCHIVE_UPLOADER` 和 `WAL_ARCHIVE_OFFSITE_TARGET`。在 systemd 部署中，把非秘密变量写入单位覆盖或环境文件，由上传器自行从秘密管理器读取存储凭据。不要把存储密钥写入 `postgresql.conf`、归档脚本或 WAL 内容。生产环境保持 `WAL_ARCHIVE_REQUIRE_OFFSITE=true`，本地归档目录只作为重试缓冲，不能作为唯一副本。

应监控 `pg_stat_archiver.archived_count`、`failed_count`、`last_archived_wal`、`last_archived_time` 和 `last_failed_wal`。持续失败时先修复上传器或目标存储，不要手工伪造成功或删除 `pg_wal` 待归档文件。同时保留与批准恢复窗口一致的基础备份和连续 WAL。

定期基础备份可使用：

```bash
PGPASSWORD="$POSTGRES_PASSWORD" pg_basebackup \
  -h primary.internal -p 5432 -U backup_basebackup \
  -D /secure-basebackup -Ft -z -X stream -c fast
```

使用单独的备份角色，仅授予 `REPLICATION` 或所需读取权限。基础备份同样需要静态加密并通过受控通道送往异地存储。

时间点恢复步骤：

1. 隔离流量，停止 API 和 Worker，记录停止时间、当前 WAL 位置和故障时间。
2. 选择早于故障时间的基础备份，并确认对应 WAL 连续且位于不可变存储。
3. 在新实例解包基础备份，创建 `recovery.signal`，配置只读的 `restore_command` 与明确的 `recovery_target_time`、`recovery_target_lsn` 或 `recovery_target_name`。
4. 启动恢复实例直至提升为可写。核对 `pg_is_in_recovery()` 为 `false`，再比较目标点前后的业务标记、账本和审批记录。
5. 若启用 pgvector，核对 `vector` 扩展版本、HNSW 索引、向量行数和实际近邻查询，随后再启动隔离 API 验证检索、文件哈希与 ACL。
6. 在确认没有重复或遗漏的外部模型和工具副作用前，不恢复 Worker 的自动领取。

## 恢复演练与证据

[dev/check-backup-restore.py](../../dev/check-backup-restore.py) 验证逻辑备份与单实例恢复。`dev/check-backup-automation.py` 验证加密定时备份脚本、OpenPGP 解密、异地上传器握手、过期清理与恢复到新实例。`dev/check-pitr.py` 使用 `archive-wal.sh`、真实基础备份和 pgvector 环境恢复到一个指定恢复点，验证归档原子提交、幂等重试、拒绝覆盖、缺少上传器时失败保护，并确认目标点之后的数据没有进入恢复库。每次演练必须记录被测提交、镜像摘要、PostgreSQL 扩展版本、备份大小、恢复耗时、数据库校验和 API 抽检结果。

本地隔离演练只能证明脚本和恢复路径。目标环境仍需批准并实测持续 RPO、RTO、跨区域复制、密钥轮换与灾难接管。相关操作说明见[备份与恢复手册](../../docs/operations/backup-restore.md)和[发布与回滚手册](../../docs/operations/release-and-rollback.md)。
