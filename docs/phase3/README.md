# 三期本地整合 · 订单答复自由画布候选

基线 `e2ecbd14fa39ad27957e0802b067d1e79ae27be0`，分支 `HH112-ux/phase3-integration`，未提交。对同基线的 W02 工作区只读取回 20 个文件，含 12 个主 Java 文件、V22、3 个测试、2 个夹具和 2 个契约文件，具体以 [SHA-256 清单](w02.sha256) 为准。排除 W02 进度、构建产物、身份及私有配置。只读核对同基线 [W01 清单](w01.sha256) 的 9 个开发后台文件、说明和 15 张 18082 截图，进度仅承接 W01 小节。两份清单路径无交集。共享入口 dev/f01.py 和 dev/f01/admin.js 与 W01 一致，沿用基线样式和计量组件。

## 启动和停止

仅限本机合成数据，模型不联网，草稿不会发送。需要 JDK 25、已缓存依赖的 Maven Wrapper、PostgreSQL 16 命令行、Python 3 和 cryptography。两个终端均在本区根目录运行。先启动临时库和 API，等出现 18383 地址。

```sh
bash dev/phase3-demo.sh
```

第二个终端启动开发后台。

```sh
python3 -B dev/f01.py --port 18101 --w01-api-port 18383 --w01-identities target/phase3/identities.json
```

打开[订单流程](http://127.0.0.1:18101/admin/workflows)，确认「W02 本机接口」。空库首次进入有已连线的示例。也可重新编排。

1. 选择「＋ 新建」，拖入提取与草稿能力。将实心端口拉到下个节点的空心端口，或依次点按两端，连成「触发输入 → 提取订单字段 → 具名审批 → 生成答复草稿 → 输出」。
2. 选中节点，在右侧配置面板检查提取映射 `input.text` 与草稿映射 `steps.extract.fields.orderId`。窄屏面板在画布下方。审批备注、位置和本地编排草稿仅保存在当前页签，不填写敏感信息。
3. 保存并发布，执行默认合成输入 `orderId: A12345`。刷新核对暂停位置、订单号、提案输入和摘要，五分钟内批准。查看执行记录，返回画布选择草稿节点核对用量和审计快照。另起两次分别拒绝、取消。

先在后台终端、再在 API 终端按 Ctrl+C。每次重启使用新页签，旧库和身份自动清除。强杀进程可能留下临时库或身份文件。

任何能访问此开发入口的人都可使用两种合成角色。代理在服务端选取身份，无登录切换。其余 F01、F02 页面使用协议回放，不要对外开放端口。

## 2026-12-28 自由画布实连验收

使用 Node 22、本机 Chrome 和 Playwright Core，离线安装需要 npm 缓存。以下前三行可独立运行，夹具自启临时开发后台。最后一行需要上面两个终端，向临时库发布版本并运行，截图写入 `target/w01/api`。以下编号来自空库。

```sh
npm install --offline --prefix target/w01 --ignore-scripts --no-fund --no-audit playwright-core@1.58.2
python3 -B dev/test_w01_proxy.py
NODE_PATH=target/w01/node_modules node dev/f01/w01-smoke.cjs
NODE_PATH=target/w01/node_modules node dev/f01/w01-smoke.cjs 18101 target/phase3/identities.json 18383 draft
```

| 实连场景 | 页面与接口核对 |
| --- | --- |
| 桌面 1360 × 970 | 从任务页经管理进入。拖入两项能力、[拖动审批节点](integration/dragging.png)、平移、缩放、复位、适配、刷新恢复布局并[拉出四条连线](integration/connecting.png)。可选线删除或从配置断开。 |
| 配置与发布 | [错误顺序](integration/topology-error.png)、断链、环、[缺失或无效映射](integration/mapping-error.png)均禁用发布和执行。[配置审批备注](integration/inspector.png)并[发布 v1](integration/editor.png)，刷新后位置和备注保留。读回两份 2020-12 schema，错误映射 400、空文本 422。v1、v2 接口定义均仅两步，审批仍为草稿前置条件，无布局或本地备注。 |
| v1 暂停 | 同键重发返回同一编号。[刷新仍暂停](integration/paused.png)，仅 extract，订单号 A12345 映射为草稿输入。author 可查绑定，reviewer 和 outsider 返回 403。author 和 outsider 尝试批准返回 403。[篡改摘要返回 409](integration/digest-conflict.png)，刷新恢复。 |
| v1 批准 | [完成、用量与审计](integration/approved.png)对应 `ecb2a044-eb13-4f79-b636-3c88ada1dd92`。w02-reviewer 在页面批准，再经代理重放同一决定，仅一条 WORKFLOW_STEP_APPROVED 和两条 WORKFLOW_CHILD_STARTED。提取和草稿模拟输入/输出分别为 195/78、68/57 tokens，费用均 UNKNOWN，合计未知。页面与子任务返回的「模拟答复草稿 · 未发送」和 A12345 一致。[草稿节点快照](integration/node-audit.png)显示用量及具名审核人。 |
| 手机视口 390 × 844 | 模拟触控添加、连线、[选节点配置](integration/mobile-config.png)，[发布 v2](integration/mobile-editor.png)，[等待审批](integration/mobile-paused.png)后 w02-reviewer [拒绝](integration/mobile-rejected.png) `1806d1aa-6c93-46d7-af14-34ac0a614ede`，FAILED / APPROVAL_REJECTED。w02-author [取消](integration/mobile-cancelled.png) `c684db70-03c3-4b6d-839f-87aa4cac2fbf`，CANCELLED / WORKFLOW_CANCELLED。刷新后两者均仅 extract，接口各有一条相应拒绝或取消审计。切回 v1 可查看完成记录。 |

代理 4/4、Chrome 独立夹具与 18101 → 18383 实连均通过。浏览器无站外请求或授权头，两种宽度均无横向溢出。日志位于本区 target/phase3 的 canvas-proxy.log、canvas-fixture.log、canvas-draft.log。开发后台与模拟服务 Ctrl+C 均退出 0，临时身份已清除，端口已关闭。

本次只验证固定顺序的自由定位和连线。未支持条件分支、多能力节点扩展或并行 DAG。撤权与超时仅有下文两套后端夹具证据，页面未撤权、未等满五分钟。手机为 Chrome 触摸模拟，未验真机或跨设备恢复。18082 [独立记录](w01/README.md)使用回显桩。F01、F02 回放和容器测试沿用前一轮记录，本次未重跑。

### 交付核对

本次同步 workflow.html、workflow.css、workflow.js 和 w01-smoke.cjs，以及说明、截图和进度。W01 25 项逐一匹配来源，W02 20 项和构建包摘要未变。相对基线 67 项变更，含两份源清单列出的 45 项、[整合摘要](integration.sha256)中的两项模拟服务文件与十五张截图、三份清单、本说明和进度。

已核对文件集合、SHA-256、相对链接和 git diff --check。Gitleaks 8.30.1 扫描变更文本及 30 张截图的本机 OCR 文本未检出泄露，OCR 可能漏字。无身份文件、目标目录或本机配置入清单。

## 可选后端检查（先停止上述服务）

需要 JDK 25、本地 Maven 缓存、PostgreSQL 16 命令行、Python 3 和 cryptography。以下检查按顺序运行，每次启动独立临时库、回环 JWT 签发端和 API，自动检查使用随机端口。

```sh
shasum -a 256 -c docs/phase3/w01.sha256 docs/phase3/w02.sha256 docs/phase3/integration.sha256
bash dev/w02-local.sh --check
bash dev/w02-local.sh --check --upgrade
bash dev/phase3-demo.sh --check
```

前两次跑原 W02 夹具，生成位为桩回显。第三次使用 [本地模拟服务](../../dev/phase3_demo.py)，只替换模型响应，按 [W02 契约](../w02-contract.md) 走平台发布、暂停、读取提案、具名决定、恢复、子 Run、审计和账本。自动检查用临时 reviewer 发出测试决定。交互模式没有自动批准。

### W01 联调入口

运行 `bash dev/phase3-demo.sh`，等显示模拟 API 地址后接入 `http://127.0.0.1:18383`。可用 `--port` 指定其他空闲高端口，保留 18081 和 18082。代理仅在服务端读取 `target/phase3/identities.json`，每次请求获取相应的 author、reviewer 或 outsider 身份，120 秒轮换。禁止浏览器读取、静态托管、输出或复制该文件。Ctrl+C 正常退出删除临时身份和库。已验证 18383 上 author 能取两项绑定，身份文件权限 0600，SIGTERM 后文件清除。

1. 使用契约中的 `order-draft` 定义和 `orderId: A12345`。只支持合成格式，一个大写英文字母加五位数字。提取结果映射到 draft.text，审批前应仅见 extract 子任务。
2. reviewer 核对目标、输入、摘要后决定。批准返回标有“模拟答复草稿 · 未发送”的答复。拒绝应使流程失败，保留提取结果。流程不查真实订单，不发消息，不写业务系统。
3. 本机模拟模型按输入消息和输出的 Unicode 字符数提供模拟用量。界面应标明模拟，费用取各子任务的 costStatus，UNKNOWN 显示未知。禁止把占位值当作实际费用或把模拟用量当作供应商账单。

## 前期后端复验

JDK 25.0.2，JAR SHA-256 `4cf90494cb1dc8465ffa4cb9441b1e5400aa96e8ba29fa758400edb247a1c919`。本区日志位于忽略目录 `target/phase3/`，不随源码交付。下列 ID 只标识已清理的合成运行，复演会生成新 ID。

| 检查 | 结果及记录 |
| --- | --- |
| PostgreSQL 16.15 空库与 V21 → V22 | fresh.log、upgrade.log 均通过。升级保留旧流程与映射，初始无授权。各库 40 次并发批准、8 次带只读核对的批准、8 次拒绝、两轮各 40 次混合争抢。混合胜出依次为空库批准和拒绝、升级库两次拒绝。每轮仅一个有效决定，提案与流程各一条决定审计。批准 2 个子任务，拒绝 1 个，每个各一次尝试、预留和结算。 |
| 阻断与隔离 | 两库均验证取消 WORKFLOW_CANCELLED、2 秒超时 APPROVAL_EXPIRED，后续决定 409。决定前撤权 403，批准后、恢复前撤步骤或只读权限、停绑定、撤审核权限及工具停用均无第二次派发。覆盖跨应用、非具名、错误摘要、轮换、重复运行、越权读取及按序评测。撤权窗口用临时库触发器控制。 |
| 模拟模型接入 | 首次缺少完整流结尾和用量帧，平台报 STREAM_INTERRUPTED。修正模拟服务后 demo-final.log 记录批准 `fd53006c-c13c-464d-bd2d-cf7dc7ecc5e8` 成功，实际调用 extract → draft。拒绝 `cdc44cdd-dd42-4bb3-b1f3-8019563ae402` 为 APPROVAL_REJECTED，仅调用 extract。均重放相同决定，调用、审计与账本无重复，三项费用状态均为 UNKNOWN。 |
| 接口 | `dev/check-openapi.py` 对比基线，通过 72 个操作。 |

### 容器回归

独立临时 Colima p3，禁用宿主目录挂载和上下文切换。初始 DNS 拒绝解析，按授权仅在该实例内恢复 DHCP 原生解析。Docker Hub 超时，使用官方 `public.ecr.aws/docker/library/postgres:18.6`，摘要 `sha256:e3d24f6906d0760bf4da0dae872415391ededefad23fd471c47dc53b0ddf3c42`，在该实例内标记为 postgres:18.6。保留 TLS 验证。临时实例、磁盘和专用配置已清理，默认实例保持关闭。

在已设置独立 Docker socket 和一次性用户目录的环境中执行 `./mvnw -o -B -ntp verify`，测试 JVM 的 user.home 指向临时目录。一次性实例内设置 TESTCONTAINERS_RYUK_DISABLED=true 和 TESTCONTAINERS_CHECKS_DISABLE=true，未验证清理辅助镜像和环境预检。实际启动 PostgreSQL 容器，测试结束确认无残留容器。verify.log 和 62 份 Surefire XML 合计 293 项，287 通过，0 失败，0 错误。运行时 36 项、JWT 隔离 18 项全部通过。未设置 k01.port、k02.port 和 k02.vision，跳过 K01ReplayTest 1 项、ScanUploadIntegrationTest 3 项和 ScanParserTest 2 项。

## 回退和未验项

停止本地夹具即可销毁临时库。代码回退使用独立的基线检出和基线构建包，配空库或迁移前 V21 快照。不要用旧版直接连接 V22 或改写迁移历史。未做存量降级、跨版本在途恢复、真实身份与费用、供应商质量、业务外发或生产部署验证。
