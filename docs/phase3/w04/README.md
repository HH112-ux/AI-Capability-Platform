# W04 受控多步骤 Agent 验收

关联三期计划第 7 节、工作项 47。接口、授权、离线选择规则和用量口径见[变更契约](../../w04-contract.md)。交付后端与离线验证脚本，没有新增页面。

## 复演

使用 JDK 25、已缓存依赖的 Maven Wrapper、PostgreSQL 16 的 initdb、pg_ctl、createdb、psql 和安装 cryptography 的 Python 3。以普通用户从仓库根目录依次执行。每次启动单独的临时库和回环 JWT 签发器，动态端口，合成输入，本机 stub。进程退出后关闭 API、签发器和数据库，清理临时目录。JWT 仅在内存中使用。不要在同一 target 中并发打包或启动这些命令。

```sh
bash dev/w04-check.sh
bash dev/w04-check.sh --upgrade
bash dev/w02-local.sh --check --upgrade
```

若要保证三轮都使用同一个 JAR，可按本次取证方式执行。macOS 使用下列路径，其他环境让 JAVA_HOME 与 PATH 指向同版本工具。

```sh
set -eu
umask 077
export JAVA_HOME=$(/usr/libexec/java_home -v 25)
export PATH="$JAVA_HOME/bin:/opt/homebrew/opt/postgresql@16/bin:$PATH"
mkdir -p target/w04 target/w02
./mvnw -o -B -ntp -DskipTests package
shasum -a 256 target/ai-capability-platform-0.4.0-beta.2.jar >target/w04/artifact.sha256
python3 -B dev/w04.py
python3 -B dev/w04.py --upgrade
python3 -B dev/w02.py --check --upgrade
shasum -a 256 -c target/w04/artifact.sha256
```

## 基线与集成边界

本地分支 `HH112-ux/phase3-w04` 从 `dea48c0` 开始，仅到 V16。为与三期本地整合区对齐，本区工作树承接 `e2ecbd1` 的 src、pom.xml、dev/check-p02.py 和三期 W02 源码、测试、夹具与契约。未改动整合区。V22 的 SHA-256 仍为 `d13f2185eecac234aab4978aee4595e851ec105b5777c988a13428e7aa4dbaae`。

相对三期 W02 整合区，源码差异仅涉及 tools 包新增 AgentController、AgentPlanner、AgentStore、AgentWorker，扩展 ToolService、WorkflowToolAccess、ToolProposalService、ToolProposalRepository、ToolProposalView 以及新增 V24。其他增量为 dev/w04.py、dev/w04-check.sh、dev/w02.py 的迁移末版断言、OpenAPI 与本工作项文档。可用 [SHA-256 文件清单](w04.sha256) 核对，清单排除共享进度和本说明。集成时仅取这些差异，保留并行工作项，合并迁移末版断言，按最终控制器重新生成 OpenAPI。当前快照对 W02 只增加 Agent 接口、类型和提案关联 ID，保留既有 operationId。

V24 不依赖 W03 的表结构。集成库须先迁移 W03 V23 再迁移 W04 V24。两轮 W04 的临时库不含 V23，升级路径在 V22 先写入两个 W02 工具及具名授权，再升至 V24，确认原授权保留且 Agent 默认无授权。W02 回归从合成 V21 流程向前升级。回退应恢复迁移前快照并配套旧 JAR，未验证生产降级。

## 证据

JDK 25.0.2，PostgreSQL 16.15，未提交工作树。被测 JAR 的 SHA-256 为 `93bdadeb85e4551bd70c7af435cf278321c141b1625c005d7563d3de926e78b3`。

两轮均通过。下列 UUID 仅用于标识已清理的合成样例，复演会重新生成。

| 路径 | 正常两步 | 16 次同意并发 |
| --- | --- | --- |
| 空库至 V24 | `96d04c33-7c2e-433f-baf4-a3a6ba38ac11` | `61d1761c-2ef0-44a4-89de-1694532ba6ad` |
| 含两条 W02 授权的 V22 至 V24 | `974bf9c3-74d1-4ea6-aa6e-b677c010c3a4` | `5dfb54ee-d0e9-4340-a3b9-b4acb0e50bd8` |

| 检查 | 两轮结果 |
| --- | --- |
| 自主选择与追溯 | order-a123 被规范化为 ORDER-A123，再由回显工具核对。已大写输入跳过转换。读取两个回执，核对步骤顺序、输入输出摘要衔接、依据、耗时、Token、模拟微单位、UNKNOWN 和输出。 |
| 隔离与白名单 | 跨应用 403，其他提交人读取或取消 404。直接调用专用工具 403。无具名授权、缺提案权限、直接写入候选均在第零步停止。同键重试返回同一任务，不同请求 409。 |
| 执行前复核 | 首步成功后分别撤销下一工具授权、停用下一工具，均只完成一步。审批人被禁用后不能决定，等待任务停止，新提案零步拦截。提交人停用后 GET 403，库中记录 ACCESS_REVOKED。 |
| 硬限额 | 非法上限 400。步数、模拟 Token、模拟微单位分别在第二步前停止。审批等待中的总超时每库连续三次记录 TIME_LIMIT。提案自身到期单列 PROPOSAL_EXPIRED。 |
| 决定与中止 | 非具名人看不到待办且读取、决定均为 403。错误摘要 409。16 次同意返回同一回执，只有一条批准审计和一次成功恢复，反向决定 409。重复拒绝无恢复。人工中止后禁止决定。 |
| 批准与撤权竞争 | 测试专用触发器在批准事务中同步撤销授权，批准回执已成立，恢复复核仍停止且无最终输出。触发器只创建于临时库，未写入迁移。 |
| 日志与清理 | PostgreSQL 与 API 无错误，API 日志未发现临时令牌、Bearer 或测试数据库密码。两轮退出清理通过。 |

曾复现总截止时间在读取提案回执期间经过，任务虽停止却记为提案到期。修正为读取后复核总截止时间，上表为修正后的结果。另一轮并行打包时，旧 JAR 的嵌套类加载发生 EOF，W02 请求超时，此后在单个稳定 JAR 上串行验证。

未运行发布级全量验证、W03 联合迁移、生产并发压测或多实例故障恢复。没有真实外网模型、写入工具、账单、真实 IdP 或前端验收。模型桩为有限目标规则，模拟预算只能检验停止机制。授权变更按数据库已提交状态生效，Worker 轮询频率会影响终态可见时间。

同一 JAR 的 W02 V21 升级回归通过。40 次并发同意、两轮各 40 次同意与拒绝竞争均只有一组决定审计，另通过有序测评、取消、超时、授权与绑定撤销、审批人停用和工具停用。三轮结束后 JAR 摘要复核一致。静态差异与敏感信息检查通过。
