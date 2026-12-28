# W01 订单答复流程联调

2026-12-28，`HH112-ux/phase3-w01` 工作区，基线与 `v0.4.0-beta.2` 均为 `e2ecbd1`。W01 只改开发后台。下列截图来自 W02 本机 HTTP 接口、独立临时库、合成身份及离线模型桩。平台版本的保存即发布只作用于该库。

## 自由画布与执行边界

![W01 拖动和端口连线](connecting.png)

本期采用方案 1。五个节点均可自由定位。W02 仍按「触发输入 → 提取订单字段 → 具名审批 → 生成答复草稿 → 输出」执行，仅提交两个 v1 能力步骤，审批沿用第二步的前置条件。坐标不决定执行顺序。多节点、条件分支与并行 DAG 属于后续方案 2。本次没有修改执行引擎、数据库、代理路由或身份边界，也没有引入运行时依赖。

- 拖动空白平移，滚轮围绕指针缩放，也可用加减按钮。适配视图显示全部节点，重置居中并恢复 100% 比例，保留节点位置。端口从实心向空心拉线，或依次点按。点线删除，也可在配置区断开指定连线。空白或 Esc 取消连线。
- 单击节点打开右侧配置，窄屏显示在画布下方。能力节点可改输入映射、查看绑定或移除。审批说明为当前页签的本地备注，仅在本页签审批时显示，不写入服务端提案，不改变审批人、期限或摘要。切勿输入敏感信息。
- 当前页签使用 sessionStorage，模拟与实连分开，按版本记录宽屏和窄屏坐标、说明及一个本地草稿。刷新后自动适配视图。新建会重置本地草稿，编辑已发布版本的连线或映射会覆盖本地草稿，原版本不变。编辑位置或说明不影响发布状态。重建临时库请开新页签。
- 在执行记录中选择执行，再回到对应版本，节点面板展示上次查看的同版本执行快照，包括能力子任务状态、模拟用量及流程审计。实时状态与批准操作均在执行记录中。

## 复演

两个终端均从 W01 根目录开始。按 W02 的 `docs/w02-contract.md` 准备 JDK 25、Maven Wrapper 缓存、PostgreSQL 16、含 cryptography 的 Python 3。首个终端独占 18082，看到 W02 地址后再启动第二个。

```sh
(cd ../phase3-w02 && bash dev/w02-local.sh)
```

```sh
python3 -B dev/f01.py --port 18101 --w01-api-port 18082 --w01-identities ../phase3-w02/target/w02/identities.json
```

整合为同一工作区后，在根目录启动 `bash dev/w02-local.sh`，其余命令去掉 `../phase3-w02/` 前缀。浏览器打开 [管理](http://127.0.0.1:18101/admin) → [订单流程](http://127.0.0.1:18101/admin/workflows)，核对页面标记「W02 本机接口」。其余 F01 页面仍为回放。默认启动不开放 W01。两个终端均用 Ctrl+C 结束。不要公开端口或静态托管 target。

1. 空库首次进入预置一张已连线的示例草稿。选「＋ 新建」，拖入或点按添加两个能力。移动节点，按上方顺序连接四条线。尝试断链、回连成环、跳过审批或清空映射，确认提示与发布、执行双禁用。恢复正确顺序及 `input.text`、`steps.extract.fields.orderId` 映射，填写审批说明，保存并发布，检查版本与绑定修订。
2. 执行合成输入 `orderId: A12345`。在审批前刷新浏览器，核对流程编号、提取结果、唯一子任务、提案目标、输入及摘要。由 w02-reviewer 在五分钟内批准，查看第二个子任务和审计。桩仅回显 A12345，未验证答复质量，无发送动作。
3. 再执行两次，分别拒绝和取消，刷新后均应只有提取子任务。切换记录回看已批准版本。版本列表来自接口，执行编号列表只存在当前页签的 sessionStorage，刷新会重新向接口取状态。

## 自动检查

使用本机 Chrome、Node 22 及项目既有 Playwright 依赖。最后一行需要上述服务，最后一个参数供 Node 在回环地址直接验证角色拒绝。去掉该参数将跳过直连权限探针。无端口参数的脚本只启动独立浏览器夹具，也可单独运行 `python3 -B dev/f01.py --port 18101 --w01` 手动查看模拟，接口失败不会自动改用模拟。

```sh
python3 -B dev/test_w01_proxy.py
npm install --offline --prefix target/w01 --ignore-scripts --no-fund --no-audit playwright-core@1.58.2
NODE_PATH=target/w01/node_modules node dev/f01/w01-smoke.cjs
NODE_PATH=target/w01/node_modules node dev/f01/w01-smoke.cjs 18101 ../phase3-w02/target/w02/identities.json
```

### 整合区交接

整合区启动 `bash dev/phase3-demo.sh` 后，以下命令分别在两个终端运行。最后两项参数指定角色探针端口和输出断言，W02 默认 `18082 echo`，整合区使用 `18383 draft`。后者核对订单号和“模拟答复草稿 · 未发送”，由整合区负责验收，未计入 W01 结果。

```sh
python3 -B dev/f01.py --port 18101 --w01-api-port 18383 --w01-identities target/phase3/identities.json
NODE_PATH=target/w01/node_modules node dev/f01/w01-smoke.cjs 18101 target/phase3/identities.json 18383 draft
```

## 本机结果

- 代理测试 4/4，覆盖开关、白名单路由、同源写入、身份文件轮换与损坏、重定向及响应泄露拦截。浏览器夹具与 W02 分别通过。浏览器无授权头和站外请求。代理固定在 product-a，提案路由使用 reviewer，其余路由使用 author，每个请求重新读临时文件。任何能访问本机开发页的人都能操作两种合成身份，不能用作真实多人登录隔离。
- W02 保存并读回两份 2020-12 schema。无效映射 400、空输入 422、篡改摘要 409 后刷新恢复。绑定列表 author 200，reviewer 和 outsider 403。author 和 outsider 决定同一提案均为 403。
- v1 执行 `e0be57c8-c410-420f-a801-2fbaf973721c` 同键重发得到同一编号，重复批准仅一条批准审计，提取和草稿各派发一次。输入/输出估计分别为 27/14、2/1 tokens。两步 costStatus 均为 UNKNOWN，界面单步及合计均为未知，忽略占位零值。v2 拒绝与取消刷新后均只见一个子任务。没有核验真实账单、真实 IdP、外部工具写入、跨设备恢复或生产环境。

| 视口 | W02 实连截图 |
| --- | --- |
| 1360 × 970 编排 | [拖动](dragging.png) · [拉线](connecting.png) · [配置抽屉](inspector.png) · [拓扑拦截](topology-error.png) · [映射拦截](mapping-error.png) · [发布](editor.png) |
| 1360 × 970 执行 | [刷新后暂停](paused.png) · [摘要冲突](digest-conflict.png) · [批准恢复、用量与审计](approved.png) · [草稿节点执行快照](node-audit.png) |
| 390 × 844 | [点按编排](mobile-editor.png) · [节点配置](mobile-config.png) · [等待审批](mobile-paused.png) · [拒绝](mobile-rejected.png) · [取消](mobile-cancelled.png) |

截图为 Chrome 全页截图，窄视口使用 Playwright 触摸模拟点按添加、连线和选节点，并断言页面无横向溢出。未做真机触摸测试。脚本每次运行会更新 `target/w01/api` 或 `target/w01/fixture`，不覆盖本目录。

## 整合清单

- `dev/f01.py`、`dev/f01/admin.js` 接入开关和原导航，`dev/w01_proxy.py` 限定回环路由。
- `dev/f01/workflow.html`、`workflow.css`、`workflow.js`、`workflow-fixture.js` 位于同一目录，沿用 app、admin 样式和 usage.js 计量规则。
- `dev/test_w01_proxy.py`、`dev/f01/w01-smoke.cjs` 为验证入口。文档包括本目录说明与十五张截图、`docs/progress.md` 的 W01 小节。不带入 target、身份文件或相邻区源码。
