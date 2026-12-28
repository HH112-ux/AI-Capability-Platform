# 三期联合候选验收 · 工作项 48

> 下文记录来源工作区的历史验收。发布分支使用 0.4.0-beta.3，复演命令已切换为该版本。发布分支的联合清单同步更新了本报告、进度与 OpenAPI 的摘要。原始运行标识、截图与候选 JAR 摘要仅对应来源验收。发布验证见[工程进度](../progress.md)。

## 候选范围

2026-12-28，分支 `HH112-ux/phase3-full-integration`，未提交工作树。HEAD 为 `dea48c0cb7862861d5970960fe996ca158f0d017`，早于三期基线。只读复制 `phase3-integration` 在 `e2ecbd14fa39ad27957e0802b067d1e79ae27be0` 上含 W01/W02 的 569 个版本控制及未忽略文件，排除本地配置和构建产物。旧 HEAD 中的 OutputValidationService.java 已随基线移除。单看 HEAD 差异会包含基线演进。

1. 在来源区核对 [W01](w01.sha256)、[W02](w02.sha256)、[演示夹具](integration.sha256) 三份清单，分别为 25、20、17 项。
2. 先核对并引入 [W03](w03/files.sha256) 31 项及进度小节，再核对并引入 [W04](w04/w04.sha256) 15 项。保留两份源清单、W04 验收说明和进度记录。源清单用于核对各自交付时的版本。
3. 两份增量清单交集为 `dev/w02.py` 和 OpenAPI。将 W02、W03、W04 的最高版本断言统一为按安装顺序核对 V1 至目标版本，检查无失败记录。升级模式在每个中间版本单独启动和关闭 JVM。联合契约来自最终 JAR 的 `/v3/api-docs`，用 JAR 中 Jackson 3 的默认格式化器输出，与 OpenApiContractIntegrationTest 一致。
4. [联合差异摘要](full-integration.sha256) 记录相对 W01/W02 来源区的变更，排除清单自身。Java、SQL 和页面实现与按顺序叠加的来源一致。整合调整限于三个 Python 回归脚本、两处画布冒烟脚本、联合契约与验收文档。

## 被测构建

- JDK 25.0.2、PostgreSQL 16.15、Python 3.15.0、Node 22.23.4、playwright-core 1.58.2、本机 Chrome。
- `target/ai-capability-platform-0.4.0-beta.2.jar`，SHA-256 `3c25131411ef2fac15979c3c43755860c5e18859440e14c98c2462adf5df2284`。沿用基线版本号，仅作本地候选。Maven 离线编译打包，9 项专项测试通过，零失败、错误和跳过。后续脚本串行使用同一文件。

## 迁移与回归

| 入口 | 观察结果 |
| --- | --- |
| W03 空库、V22 → V23 → V24 | 空库直达 V24。升级后 V22 旧定义执行成功。两库均通过 scan → OCR、text → parse、四客户端同键防重、双支入队及一次汇合。每次成功运行四次尝试、四笔预留及四笔结算。汇合前重启保持子任务 ID，账本未重复。 |
| W03 失败路径 | 预算降至 16,785,183 模拟微单位时并行批次回滚。另通过非法图、租户隔离、输出无效、单支超时或取消、父级取消或超时、兄弟分支取消。 |
| W04 空库、V22 → V23 → V24 | 两库均通过。升级后保留两条 W02 授权，初始 Agent 授权为零。两步工具调用可按回执追溯，摘要前后衔接。白名单、跨主体访问、撤权、停用、步数、Token、模拟费用和人工中止均按预期阻断。两库各三次总超时均为 TIME_LIMIT，提案到期单独记录。 |
| W04 审批 | 每库 16 个并发同意返回同一回执，只恢复一次。通过拒绝、批准后恢复前撤权、审批人及提交人禁用。API 日志未发现测试令牌或数据库密码。 |
| W02 V21 → V22 → V23 → V24 | V21 已发布定义与输入映射保留，未自动授权。40 次同意、8 次同意、8 次拒绝、两轮各 40 次混合决定均只产生一组决定审计。通过顺序测评、取消、超时、审批及读取授权撤销、绑定失效、审批人及工具停用。 |
| P02 与联合 OpenAPI | 生成、独立复跑快照比对均通过，覆盖 JWT、租户隔离、并发、生命周期审计、停用与开发模式。分别相对 W01/W02、W03、W04 运行 check-openapi.py 均通过。75 个操作、70 个路径、90 个 schema，路径及 schema 名称集合分别等于 W03、W04 并集。 |
| Python | unittest 发现 94 项全部通过。单独再跑 dev/test_w01_proxy.py，4 项通过，未重复计入总数。 |
| W01 | 模拟及实连均通过自由拖拽、映射、发布、刷新恢复、审批、用量、审计、拒绝、取消、历史与窄屏。实连额外覆盖 400/422、角色 403、摘要 409、重复批准一组决定和两个子任务。 |
| W03 画布 | dev/w03-smoke.sh 通过非法图拦截、扫描件 OCR、文本直解析、双支汇合、刷新恢复、触控详情、取消及改线后换路。同一脚本随后运行 W01 实连。 |

联合 OpenAPI SHA-256 为 `a3d7204d10c5f688ddd321178b2a2b8ac413e7686d01dafd833e49afb0c21c8d`。JAR 内全部 24 个 SQL 文件与源码逐字节一致。以下为本轮临时库的部分运行标识，库已销毁，无法在线查询。

| 场景 | 空库 | 升级库 |
| --- | --- | --- |
| W03 汇合前重启 | `51773d05-6ed9-4a3f-b3dc-b946b14517f8` | `78ca12dc-8178-486d-a88f-eb1f4d5b42c4` |
| W04 并发批准 | `48ff3b77-9f98-4dc4-96df-ff9da798540f` | `cfae738a-508c-4b02-9eeb-b3ae862bafbe` |

## 复验发现与处理

首次画布冒烟日志显示通过，外层 zsh 收集退出码时遇到只读变量。重新执行时，扫描件的两个分支和汇合均已完成，测试仍等待摘要卡片进入 RUNNING，9 秒后超时。原夹具的工作流重试间隔与页面轮询间隔均为 200 ms，页面可能错过整个中间状态。

只在 `dev/w03-smoke.sh` 启动 W02 时设置 `W03_CANVAS_SMOKE=1`，将夹具复核子任务的间隔调为 800 ms。冒烟继续等待摘要卡片运行中，并增加关键词卡片同时为 RUNNING 的断言。页面、服务默认配置、JAR 和 W02 --check 的间隔均未改变。

修正后在同一 JAR 上连续两次运行 `bash dev/w03-smoke.sh`，退出码均为 0。两轮扫描件运行分别为 `63d4bc29-ae8d-47f8-bfb5-61c04d100f1a`、`72b956a3-78e4-4692-a4c2-28fe1c58fe8d`。两轮 W01 实连审批也均通过。

## 复演

在本区根目录使用普通用户、已缓存 Wrapper 和 npm 依赖、Python cryptography、本机 Chrome。P02 占用回环端口 18092、15492，画布默认使用 18383、18384，其他夹具动态选端口。不要并发打包或复用测试库。

```bash
set -eu
umask 077
export JAVA_HOME=$(/usr/libexec/java_home -v 25)
export PATH="$JAVA_HOME/bin:/opt/homebrew/opt/postgresql@16/bin:$PATH"
export NODE_PATH="$PWD/target/w01/node_modules"
unset PLATFORM_UPDATE_OPENAPI
mkdir -p target/w02 target/w04 target/full
shasum -a 256 -c docs/phase3/full-integration.sha256
npm install --offline --prefix target/w01 --ignore-scripts --no-fund --no-audit playwright-core@1.58.2
./mvnw -o -B -ntp -Dtest='Workflow*Test,WorkerServiceTest,JsonSchemaServiceTest' package
shasum -a 256 target/ai-capability-platform-0.4.0-beta.3.jar >target/full/jar.sha256
python3 -B dev/w03.py
python3 -B dev/w03.py --upgrade
python3 -B dev/w04.py
python3 -B dev/w04.py --upgrade
python3 -B dev/w02.py --check --upgrade
PLATFORM_UPDATE_OPENAPI=1 P02_OPENAPI_OUTPUT=target/full/api.json python3 -B dev/check-p02.py
python3 -B dev/check-p02.py
api=docs/openapi/platform-v1.json
python3 -B -c 'import json,sys; assert json.load(open(sys.argv[1])) == json.load(open(sys.argv[2]))' target/full/api.json "$api"
for d in integration w03 w04; do
  test -s "../phase3-$d/$api"
  python3 -B dev/check-openapi.py "$api" --baseline "../phase3-$d/$api"
done
python3 -B -m unittest discover -s dev -p 'test_*.py'
python3 -B dev/test_w01_proxy.py
node dev/f01/w01-smoke.cjs
bash dev/w03-smoke.sh
shasum -a 256 -c target/full/jar.sha256
git diff --check
```

复演仅将实时契约导出到 target 并校验，不覆盖签收快照。三份基线比对需要同级来源工作区。打包时间可能影响新 JAR 的摘要，复演时比较该轮测试前后摘要。截图保留在本地 target/w01 和 target/w03，来源区文档里的截图与运行 ID 属于单项验收。

## 边界与清理

采用同一候选 JAR 配合 Flyway target 构造中间版本和合成旧数据。未使用历史二进制或生产备份，未测降级、生产升级、真实外网、IdP、账单、写工具、真实 OCR、移动真机、任意嵌套图、多实例故障恢复或发布级全量容器套件。图分支限单能力步骤，审批走顺序流程。Agent 使用离线规则和模拟预算，真实费用为 UNKNOWN。未提交、推送、合并或部署。

修正后再次执行 W02 V21 升级，审批与撤权通过。复核 JAR 摘要未变。与来源工作树逐文件对照，含本报告与摘要清单在内共 601 个文件，相对 W01/W02 来源新增 32 个、修改 18 个、无删除。联合清单校验 49 项通过。将 Git 跟踪及未忽略的现存文件复制到临时目录，用 Gitleaks 8.30.1 的 dir 模式加 --redact 扫描，无发现。git diff --check 通过。

本次启动的回环签发器、API、代理、浏览器和临时 PostgreSQL 均已退出，18092、15492、18383、18384 无监听，未残留本次身份文件。机器上早于本轮启动的其他夹具未操作。
