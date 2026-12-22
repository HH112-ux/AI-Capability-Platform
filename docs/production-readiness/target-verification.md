# 部署方目标环境实测记录模板

本模板面向部署开源平台的组织在自身环境完成 P1 至 P8 验收；这些目标环境专属项不阻断开源平台发布候选，平台方不以本地合成证据代替部署方结论。当前状态为待实测。每次记录目标环境代号、应用提交、OCI 摘要、配置版本、数据授权单、测量起止 UTC、负责人、复核人、报告校验和及结论。令牌用独立目录中的 0400 或 0600 普通文件。禁用跳转，只接受 HTTPS 或数字回环 HTTP。令牌及原始响应不入库。

部署前先按[目标环境预检](target-preflight.md)填写目标环境描述清单并运行 `dev/check-target-preflight.py manifest --manifest ... --output-dir ...`，确认预检通过且参考部署清单的连接预算、生产配置和秘密注入无阻断项。预检结果不代表下列任何目标验收已经完成。

## 身份验证

使用受控夹具准备具备 knowledge.read 的有效身份和只改变指定条件的反例。审批列表使用具备 tools.review 的独立审批人。探针按用例名读取同名令牌文件。按环境变更顺序分别执行以下命令，测试身份和管理操作由授权方提供。

```bash
python3 dev/check_target_access.py --base-url "$API" --application "$APP" --token-dir "$TOKEN_DIR" --case valid --case wrong-audience --case missing-claims --case expired --case wrong-app
python3 dev/check_target_access.py --base-url "$API" --application "$APP" --token-dir "$TOKEN_DIR" --case new-key --case retired-key
python3 dev/check_target_access.py --base-url "$API" --application "$APP" --token-dir "$TOKEN_DIR" --case disabled-app --case disabled-tenant
python3 dev/check_target_access.py --base-url "$API" --application "$APP" --token-dir "$TOKEN_DIR" --case revoked --case revoked-reviewer
python3 dev/check_target_access.py --base-url "$API" --application "$APP" --token-dir "$TOKEN_DIR" --case old-after-restore --case renewed --case reviewer
```

分别测试应用停用和租户停用，避免两个用例共用同一个停用原因。探针只测只读接口的状态和单次耗时。另记 IdP 事件发生、同步接收、决策落库、首次 API 拒绝、SSE 断流、Worker 拒绝、旧 JWKS 退役时间及审计编号。确认反例未因令牌提前过期而误通过。另存审批决定隔离、并发撤权、恢复后旧任务与旧令牌拒绝及新令牌成功的证据。

## 双模型验收

按[模型评测说明](model-quality.md)在独立测试应用中分别运行，显式传入 --provider deepseek 或 --provider ollama，使用相同应用标识、知识库快照、标签集与 TOP K。仅经审批的数据可出域。账单逐笔核对金额，只有明确选择 ollama 可使用已确认零价且没有请求 ID 的例外。保留语料和账单哈希、模型实际版本、配额、费用币种及所有门槛。报告目录位于工作树外。

```bash
python3 dev/compare_model_reports.py "$CLOUD_REPORT" "$LOCAL_REPORT"
```

对照要求两个单独门槛均通过，并有正例、拒答、字段依据及延迟分母。人工核实服务器实际版本、模型路由、限流/降级行为和输入授权，报告中的供应商由操作者声明。知识问答目前仅使用本地选证或确定性路径，不能将其作为云端生成能力的评分。任何对照结果均不授予发布权。
