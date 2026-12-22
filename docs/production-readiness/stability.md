# RC1 本地容量与故障恢复基线

使用合成数据、短生命周期的独立 Compose 项目、PostgreSQL 18.6、一个 API、两个 Worker、隔离解析器和 Worker 本地的 Ollama 协议模拟服务。向量为本地测试桩。Docker 必须预载指定应用镜像、postgres:18.6 和 python:3.12-slim。应用镜像需含完整 Git 提交的 OCI revision 标签。使用支持 !override 和 !reset 的 Compose 版本。

```bash
python3 -B -m unittest dev/test_check_stability.py
python3 -B dev/check-stability.py --image "$CANDIDATE_IMAGE" --seconds 60 --clients 4 --output-dir "$NEW_REPORT_DIRECTORY"
```

指定空目录保存 stability.json 和 stability.md。报告附带被测镜像 ID、架构、源码提交、驱动脚本 SHA-256 和虚拟机资源配置。脚本不读取本地 .env，生成临时数据库口令，API 仅绑定随机回环端口。故障注入只使用本轮新建服务的容器 ID。退出时删除模拟服务、临时栈及卷，并核对资源清理结果。失败时检查 phase、failure 和 cleanedUp，若清理失败，按 cleanupProject 精确检查遗留的项目资源。

## 测量口径

四个默认 Run 客户端各自循环异步提交和轮询至终态，另有两条独立 Markdown 上传流和目录、检索、引用问答各一条请求流。读取流每次请求完成后等待 100 ms。闭环负载的每秒成功数使用包含排空的墙钟时间。accept、completion 和 endToEnd 对应同一批 Run 的不同阶段，不能相加。P50、P95、P99 为成功请求的最近秩分位，失败单列。dispatchMs 使用数据库时钟对比任务可用和首次启动时刻。

API 连接池、排队、租约、解析槽位和 Worker 心跳来自实际 Prometheus 导出。CPU 百分比和内存 MiB 使用 docker stats 轮询，CPU 可超过 100%。采样间隔包含采集本身的耗时，最大采样值可能错过瞬时峰值。受理 P95、调度 P95 和一次租约到期接管与架构设计值分开比较，任一参考值超标应调查。PASS 表示演练行为断言通过，不能替代生产放行。

## 注入与边界

- 六个相同幂等键并发请求应只有一次供应商调用和一次结算。相同键改输入应返回 409。
- 模型先返回 429，再触发超时，备用模型成功且费用标记估算。检查实际调用顺序、Retry-After 和恢复后的主模型。
- 停止解析器后上传应返回 503 且无文档写入。重启后重新上传并检索。
- 用短事务锁住个人访问决定表，观察 API 池占满、等待、超时和解锁后的恢复。独立停止数据库，验证聚合指标失效、恢复和后续 Run。
- 暂停一个 Worker，确认另一个同时持有 PREPARED 和 SUBMITTED，再对其发送 SIGKILL。幸存者只能接管尚未提交的任务。已发出的调用保持外部结果未知并等待对账。

生产准入仍需使用批准的目标实例、限额和语料，运行多档并发、足量持续负载和重复故障试验，记录各档原始分母、错误预算、SSE 时延、容量拐点与资源余量。真实模型、持续长稳、告警路由与值班响应需要独立证据。
