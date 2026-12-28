# W03 条件分支与并行执行验收

2026-12-28 本地工作树 `HH112-ux/phase3-w03`，HEAD `dea48c0cb7862861d5970960fe996ca158f0d017`。该分支早于三期基线，本区承接 `e2ecbd1` 内容和集成区未提交的 W01/W02 代码。未提交、推送、合并或部署。工作树 JAR SHA-256 为 `45d16ef57514b1ba4449ba0152c52d26fdbe28d3960fc915d6e24df44c64a0e7`。见 [接口与迁移说明](../../w03-contract.md)、[完整发布样例](../../../dev/f01/graph.json) 和 [OpenAPI](../../openapi/platform-v1.json)。

[W03 文件摘要](files.sha256) 仅列出相对三期集成区的交付文件，另行合入 docs/progress.md 顶部 W03 小节。可在根目录运行 `shasum -a 256 -c docs/phase3/w03/files.sha256`。

## 复演

在仓库根目录执行。环境为 JDK 25.0.2、Maven Wrapper 本地缓存、PostgreSQL 16.15、Python 3.15 与 cryptography、Node 22.23.4、playwright-core 1.49.0 和 Chrome 159。确保 java、initdb、pg_ctl、psql 等在 PATH，Node 可解析 playwright-core。测试使用回环 JWT 签发器、离线桩和临时 PostgreSQL。不要使用生产连接或把 target 作为网站目录。

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 25)  # macOS
export PATH="$JAVA_HOME/bin:/opt/homebrew/opt/postgresql@16/bin:$PATH"
umask 077
mkdir -p target/w02
./mvnw -o -B -ntp -Dtest='Workflow*Test,WorkerServiceTest,JsonSchemaServiceTest' package
python3 -B dev/w03.py
python3 -B dev/w03.py --upgrade
python3 -B dev/w02.py --check --upgrade
python3 -B dev/check-p02.py
python3 -B -m unittest discover -s dev -p 'test_*.py'
node dev/f01/w01-smoke.cjs
bash dev/w03-smoke.sh
```

W03 两轮分别选取临时端口。P02 使用 18092 和 15492。浏览器脚本默认 18383 和 18384，可用 W02_PORT 与 W03_UI_PORT 改写，自动启动并回收 W02 JWT 服务与 F01 代理，截图输出在 target/w03。W02 的 --upgrade 从 V21 开始，原契约中的 V22 为当时最高版本，本区验到 V23。

手动演示可在一个终端运行 `W02_PORT=18383 bash dev/w02-local.sh`，出现地址后用另一终端运行 `python3 -B dev/f01.py --port 18384 --w01-api-port 18383 --w01-identities target/w02/identities.json`。打开 [文档画布](http://127.0.0.1:18384/admin/document-flow)，发布版本，选扫描件或文本并执行。点击节点查看输入映射和结果。点连线删除，点上游实心端口再点下游空心端口连接。先断开条件到 OCR 的连线，再将它接回，文本将改走 OCR。两端 Ctrl+C 结束。

## PostgreSQL 与 JWT

同一组断言在空库直达 V23 和 V22 合成旧定义升级至 V23 两轮均通过。升级后旧单步定义实际执行成功，V22 文件与集成区 SHA-256 一致。下表 ID 对应已清理的合成运行。

| 场景 | 空库 | 升级库 |
| --- | --- | --- |
| scan → ocr | `e5075aae-4e68-44d5-a610-071cdebc115e` | `a57ad459-aa5b-4c5b-baa8-8fc5daf673d4` |
| text → parse，汇合前重启 | `74e08690-112e-4e2c-a2a1-9db95f467be1` | `53378fe1-7ae8-460d-8969-0bd30da1fe73` |

- 四客户端同键并发只产生一个父运行，换输入返回 409。选中步骤、分析、摘要、关键词共四个子任务，各一次桩调用，预留和结算各四行。跳过节点有审计，无子任务。检查全部节点状态事件、四次派发与一条完成审计，最终对象等于两路结果。
- 测试库触发器推迟最后两项工作领取，确认两条分支均已入队。只释放摘要后，父流程仍在运行且无输出。停止 JVM，释放关键词并重新启动，四个 ID 全部不变，完成一次汇合。该测试覆盖已提交检查点后的进程重启。
- 提取字段限定枚举触发 OUTPUT_INVALID，摘要被取消。单支超时令父流程失败，单支取消或父级取消令父流程取消，父超时返回 TIMED_OUT。未完成的排队兄弟被取消，无汇合输出。
- 将上限从本次累计预留 16,785,184 调到 16,785,183 微单位，得到 BUDGET_EXCEEDED。数据库只留下前两项，整个并行批次回滚，失败审计记录已预留总额。模拟费用未知。
- 重复分支、同级依赖、引用可能跳过的步骤、图内审批和无效条件均为 400。同应用其他提交人读、审计和取消均为 404，其他租户同名应用读取为 404，错误应用和审核身份为 403。
- Maven 9 项单测、Python 94 项、P02 JWT 与 OpenAPI 快照比对、W02 V21 升级后的并发决定与撤权、W01 模拟及实连浏览器回归通过。W02 实连批准运行 `2554ffc0-d087-46cc-ae02-72a608287b4c`，同时覆盖拒绝、取消和历史恢复。

## 浏览器证据

| 视口与操作 | 截图与结果 |
| --- | --- |
| 1440 × 940 拖动节点、清空后逐条连线 | [缺少汇合输入时禁止发布](incomplete.png)，回路也被拦截 |
| 扫描件，刷新后恢复 | [两支均已派发](fanout.png) → [汇合成功](scan.png)，`84fb9441-eb7c-455f-9a38-9723047d24fa` |
| 390 × 844 触控 | [文本直解析及关键词详情](mobile.png)，`b246b660-5307-4f30-8fd5-38e2fc5d138e`，另测[取消](cancel.png)与 320 像素宽度 |
| 调整条件出线顺序后重新发布 | [文本改走 OCR](rewired.png)，`62883970-6980-4dcd-8f75-e880cd11419e` |

浏览器断言页面无横向溢出、无脚本异常、无外域请求、无 Authorization 请求头。所有本次自启服务和临时身份已清理。未测试真机、真实文件与 OCR 质量、外部服务或账单、任意嵌套 DAG、运行中供应商调用崩溃、生产升级回退和全量容器套件。示例图限定每条分支一个能力步骤，工具与审批仍走 W02 顺序流程。
