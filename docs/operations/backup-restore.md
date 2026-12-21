# 备份与恢复手册

本文规定 AI Capability Platform 的 PostgreSQL 备份、隔离恢复演练和事故恢复流程。当前所有平台事实均在一个 PostgreSQL 数据库中，包括发布与绑定、Run 与租约、预算账本、审批、工作流、审计、文档修订与 ACL、文件原件、解析片段和向量。数据库之外没有独立对象存储需要同步备份。

## 数据与恢复边界

| 内容 | 是否包含在逻辑备份 | 恢复注意 |
|---|---|---|
| Flyway 结构、约束、索引、RLS 和函数 | 是 | 目标数据库版本需与源库一致 |
| 应用表数据、文件原件 `bytea`、片段、向量、ACL | 是 | 使用应用 API 与数据库记录交叉核对 |
| 数据库角色、口令和集群配置 | 否 | 在目标实例由部署流程预置 `ai_platform_owner`、`platform_runtime` 和 `platform_migrator` |
| pgvector 扩展 | 取决于安装位置与权限 | 部署方需在目标实例准备同版本扩展，恢复后确认 HNSW 索引存在 |
| 模型、IdP、工具和外部服务状态 | 否 | 外部调用和副作用由各自权威系统核对 |
| 备份频率、异地副本、加密与保留期 | 由部署方配置 | 仓库当前没有定时备份或 PITR 自动化，发布前必须补齐 |

`pg_dump` 可以生成一致的数据库快照，但它只覆盖备份时点。备份之后完成的外部模型调用、工具调用、审批和通知可能不在恢复后的账本或运行记录中。RPO、RTO、备份保留期和异地保存要求需在目标环境批准并记录，当前没有实测生产指标。

## 角色与凭据准备

`pg_dump` 不导出集群角色和口令。恢复到新 PostgreSQL 实例时，部署流程需要先创建数据库和三个独立角色，并注入随机口令。本地参考实现见 [dev/init-database.sh](../../dev/init-database.sh)。

```sh
# 在目标 PostgreSQL 初始化流程中执行，不在命令行或日志中展示口令
# 1. 创建 ai_platform 数据库与 ai_platform_owner
# 2. 通过秘密注入提供两个口令
# 3. 执行仓库中的初始化脚本创建 platform_runtime 与 platform_migrator
```

生产备份和恢复应使用秘密管理器或容器内环境变量，不要把数据库口令放进 URL、Shell 历史、备份说明或工单。运行账号只处理业务请求，迁移账号只执行 Flyway，恢复操作使用受控管理账号。

## 备份操作

以下命令在 Compose 参考部署中执行，归档文件由标准输出写入受控存储：

```bash
docker compose exec -T postgres sh -c \
  'PGPASSWORD="$POSTGRES_PASSWORD" exec pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --format=custom' \
  > /secure-backup/platform-$(date -u +%Y%m%dT%H%M%SZ).dump
```

每次备份后立即核对归档可读并包含关键表：

```bash
docker compose exec -T postgres pg_restore --list \
  < /secure-backup/platform-20261221T000000Z.dump
```

归档中应包含 `flyway_schema_history`、`knowledge_documents`、`knowledge_document_revisions`、`knowledge_file_objects`、`knowledge_chunks`、`knowledge_chunk_embeddings`、`knowledge_index_revisions`、`ai_runs`、`ai_run_attempts`、`platform_budget_ledger`、`platform_workflow_runs`、`platform_tool_proposals`、`platform_outbox`、`platform_worker_heartbeats` 等表，以及 `platform_runtime_work_metrics()` 与 `platform_runtime_worker_metrics(integer)` 聚合函数。

备份文件含完整业务内容、文档原件和审计记录，应按生产敏感数据管理，启用静态加密、访问审计和防篡改存储。升级发布前应暂停写入或降低流量，并在备份完成后记录对应时间点。

## 隔离恢复演练

恢复演练不能只对生产库执行 `pg_restore`。应新建隔离 PostgreSQL 实例和空数据库，完成恢复与 API 验证后再决定是否用于事故切换。

1. 准备工作目录和随机口令，启动与源库相同主版本的 PostgreSQL 18.6。
2. 执行初始化脚本创建运行账号与迁移账号，确认目标库无业务表。
3. 使用单事务恢复归档：

```bash
docker compose exec -T postgres-restore sh -c \
  'PGPASSWORD="$POSTGRES_PASSWORD" exec pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --exit-on-error --single-transaction' \
  < /secure-backup/platform-20261221T000000Z.dump
```

4. 核对 Flyway 历史与源库一致，包括 V1 至 V14 的版本、校验和与成功状态。
5. 核对迁移账号拥有的表与函数数量、外键、RLS 与强制 RLS 状态、文档修订、ACL、文件对象 SHA-256、片段、向量、账本、审批和运行记录。
6. 使用恢复后的数据库启动一个 API 实例。验证 `/actuator/health/readiness`、文档列表、受限文档不可见、搜索、引用问答、文件下载字节与哈希、索引代次和向量路径，并确认 `/actuator/prometheus` 中 `platform_work_metrics_up` 为 1，证明恢复后的 V14 聚合函数可由运行账号执行。
7. 与源库做差异核对。源库在备份后发生的删除或更新不应出现在恢复库中，备份后的新数据不应覆盖旧快照。
8. 保存演练时间、归档大小、恢复耗时、校验结果、失败项和资源清理结果。

## 仓库演练脚本

[dev/check-backup-restore.py](../../dev/check-backup-restore.py) 在随机项目、随机口令和随机端口上自动完成以下流程：

- 构建当前代码镜像，或通过 `--image` 使用已构建的不可变候选镜像。
- 启动隔离 PostgreSQL 与 API，创建普通文档、受限文档、上传原件和向量。
- 执行 `pg_dump --format=custom`，检查归档包含关键表、V14 聚合函数与当前迁移目录对应的 Flyway 历史。
- 在源库删除文档并生成新修订，使源库明显偏离备份时点。
- 在第二个全新 PostgreSQL 实例中执行单事务 `pg_restore`。
- 比较两套数据库的 Flyway 历史、表所有权、聚合函数、文档状态、ACL、文件元数据、片段和向量数量。
- 启动恢复后的 API，验证可见文档、受限文档隔离、搜索、索引代次、原件字节和 V14 运行指标导出。
- 清理临时容器、网络、卷，以及脚本自己构建的镜像。

在候选镜像上运行：

```bash
python3 dev/check-backup-restore.py --image <候选镜像标签或摘要>
```

脚本只接受随机生成的测试口令，并在错误输出中屏蔽口令。它不读取 `.env`，也不调用真实模型或 IdP。

## 事故恢复流程

1. **隔离流量。** 暂停 API 新请求，停止或缩容 Worker，记录停止时间、当时提交和告警。不要继续允许新的外部调用。
2. **保护现场。** 保留故障实例日志、容器状态、最近备份和审计信息。不要在原实例上直接覆盖数据。
3. **确定恢复点。** 选择能证明完整且尽早恢复的备份。记录该备份到故障时刻之间的数据缺口。
4. **准备目标实例。** 配置 PostgreSQL 18.6、角色、权限、必要扩展和秘密。若使用 pgvector，确认扩展版本和索引可用。
5. **恢复并核对。** 执行单事务恢复、数据库一致性和 API 权限抽检。确认应用健康、迁移版本和敏感数据范围。
6. **核对运行与外部副作用。** 检查 `ai_runs`、`ai_run_attempts`、`platform_workflow_runs`、`platform_tool_proposals`、`platform_outbox` 和预算账本。对 `PREPARED`、`SUBMITTED` 等未决尝试，以及可能已经外发的模型或工具调用，先与上游回执对账，再决定重新调度。不要自动重放可能已经产生副作用的动作。
7. **切换并观察。** 更新数据库连接秘密，先启动一个 API 实例完成健康和权限检查，再启动 Worker 和其余 API 副本。观察错误率、连接池、队列和审批状态。
8. **记录结论。** 记录实际恢复时点、丢失数据、重复或漏记外部调用、恢复耗时、批准人和后续修复计划。

## 验证边界

当前演练覆盖 PostgreSQL 18.6 单实例逻辑备份、空实例恢复、API 可见性和代表性知识数据。尚未验证以下内容：

- 持续 WAL 归档、时间点恢复、流复制和跨区域恢复。
- 百万级文档、向量和运行记录下的备份耗时、恢复耗时与空间占用。
- pgvector 扩展 HNSW 索引在大规模数据上的恢复或重建耗时。
- 云托管 PostgreSQL 的自动快照、权限差异和加密密钥轮换。
- 外部模型费用账本在备份时点与供应商账单的逐笔核对。

相关文档：

- [发布与回滚](release-and-rollback.md)
- [监控、指标与告警](monitoring.md)
- [发布候选验收与 Go/No-Go](../release-readiness.md)
