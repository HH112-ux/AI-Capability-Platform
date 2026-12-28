# X03 · 更多模型适配

2026-12-28，工作项 50。[接入契约](../../x03-contract.md) · [三期基线](../../phase3/full-integration.md) · [X03 增量清单](files.sha256)

分支 `HH112-ux/phase4-x03` 的 HEAD 是 `dea48c0`。本地先按三期联合清单核对来源，再承接 601 份文件（`e2ecbd1` 加 W01–W04）。相对联合工作树的增量见清单，排除清单自身。旧 HEAD 的差异还包含基线演进。未改 V1–V24、公开 API 或版本号。

## 接入和切换

在 API 和 Worker 使用相同的部署配置。以下示例端口只作说明，复演时模拟端自行分配端口。保持全局 `platform.model.mode=stub`，只有显式绑定才会调度命名部署。

```yaml
platform:
  routing:
    deployments:
      new:
        provider: vllm
        url: http://127.0.0.1:8123/v1
        model: mock-served
        grants: [local-development-tenant/product-a]
        disabled: false
```

`ModelRouting` 校验端点、模型及授权。`ModelRoutes` 只在创建客户端和调用执行器时映射到 OpenAI 协议，保留 `provider=vllm`、`resource=@new` 和 `modelVersion=mock-served`。不新增 SDK。沿用平台的 `/candidates`、评测、`/promote` 和 `/rollback`，按绑定修订切换 `textModel` 或 `extractionModel`。同提供方备选示例为 `@new|@backup`。停用部署时设置 `disabled: true` 并重启加载配置。

## 同批对照

评测集 `x03-samples` 第 1 版，固定提示词和三条合成课程提醒，按相同 caseId 顺序逐条比较输出。模拟旧部署在第三条省略时间地点，新部署原样返回。延时取评测结果 `durationMillis`，包括本地应用与 HTTP 开销，模拟端分别等待 12 和 22 ms。每组只跑三条，结果用于核验平台计量与门禁，不代表真实模型质量或性能。

| 部署与服务模型 | 通过数（两库一致） | 空库逐条 ms | V24 升级逐条 ms | 单条输入/输出 Token | 每批模拟微单位 | 真实费用 |
| --- | ---: | --- | --- | --- | ---: | --- |
| OpenAI `@old` / mock-original | 2/3 | 38, 19, 19 | 39, 19, 18 | 12/6 | 72 | 未知 |
| vLLM `@new` / mock-served | 3/3 | 29, 31, 31 | 31, 27, 29 | 12/8 | 144 | 未知 |
| vLLM `@unknown` / mock-unpriced | 3/3 | 31, 30, 30 | 28, 30, 27 | 12/8 | 未知 | 未知 |

模拟输入/输出单价分别为每 Token 1/2 和 2/3 微单位，结算状态为 ESTIMATED。`@unknown` 无费率，`pricingConfigured=false`、`usageStatus=ESTIMATED`、`costStatus=UNKNOWN`，不把内部数值占位计作免费。

## 验证证据

- JDK 25.0.2、PostgreSQL 16.15、Python 3.15.0。基线 JAR SHA-256 为 `3c25131411ef2fac15979c3c43755860c5e18859440e14c98c2462adf5df2284`，与三期联合验收一致。X03 JAR 为 `16eadb73755d5f69f9eaf8c820223249b89f73fc330bfe378d5d3b49c85b6c3c`。
- Maven 专项 80 项通过，零失败、错误或跳过。四种提供方各自覆盖结构化与普通流、已见增量后的中断、首段前回退。Python 单测 94 项通过。两库运行中的 OpenAPI 均与仓库 JSON 全量相等，相对三期 75 项操作契约检查通过。
- 两个独立临时库均按安装顺序核验 V1–V24 且无失败。升级库先由三期 JAR 建库并完成 Run `15091553-e540-4571-8a02-1bf6a16415ac`，关闭 JVM 后由 X03 打开同库，旧快照一致。无新迁移。
- 空库旧、新评测 ID 分别为 `482f2b73-f7b4-48d0-9414-1af88b822abc`、`c92e875b-5d16-4a09-8ce1-6785766d6648`。升级库分别为 `36767372-bb16-46f0-aeac-4bed19239bdb`、`bcb65f17-1137-49ac-9c0a-566ee1c4cfb5`。
- 两库均先通过评测发布新候选，再回滚并确认新请求走旧部署。回滚后按 Run ID 重读新旧执行与评测，用 `ai_runs.model_calls`、`ai_run_attempts` 和 `platform_budget_ledger` 核对提供方、部署、模型、请求 ID、Token 和唯一结算，同时查到完成、发布、回滚审计。新部署 Run 分别为 `3bdd6c84-a5cb-4021-b1bf-90181eb1fdec`、`6e335bac-8660-4c6c-906f-2ce1198d4284`。禁用的 `@off` 在列表不可见，候选绑定返回 503 MODEL_DISABLED，模拟端未命中。
- 两库结构化 SSE 均验证严格 JSON Schema 请求、断点续读与完整重放。正常流 6 个增量，长度错误流 6 个增量后 OUTPUT_INVALID，三条 LENGTH_MISMATCH，仍保留计量回执。中断与取消各见 1 个增量，分别为 STREAM_INTERRUPTED 和 RUN_CANCELLED，均无最终候选，只有待核对流水。启用一次重试及备选时每次仍仅命中主部署一次。DELETE 后模拟端在 3 秒内检测到连接关闭。
- 临时数据随复演结束销毁，ID 仅用于对应本轮输出。未使用真实模型、真实凭据或供应商账单，未做容器全量、生产环境、性能或真实 vLLM 服务验收。

## 离线复演

要求 Maven Wrapper、依赖、本地 PostgreSQL 工具和 Python cryptography 已就绪。先将三期联合候选的已核验 JAR 放在当前工作区 `target/x03-base.jar`。以下命令从只读参考区复制已有包，若无包，可在临时目录复制三期源码后用 `./mvnw -o -B -ntp -DskipTests package` 构建。不要在来源区执行构建。

```bash
set -euo pipefail
export JAVA_HOME=$(/usr/libexec/java_home -v 25)
export PATH="$JAVA_HOME/bin:/opt/homebrew/opt/postgresql@16/bin:$PATH"
base=../phase3-full-integration
jar=ai-capability-platform-0.4.0-beta.2.jar
mkdir -p target
if [ ! -f target/x03-base.jar ]; then
  cp "$base/target/$jar" target/x03-base.jar
fi
echo '3c25131411ef2fac15979c3c43755860c5e18859440e14c98c2462adf5df2284  target/x03-base.jar' | shasum -a 256 -c -
./mvnw -o -B -ntp -Dtest=VllmDeploymentTest,ProviderProtocolTest,K03RoutingTest,ModelCallExecutorTest,ModelGatewayTest,ModelPropertiesTest,ModelExecutorStructuredStreamingTest,StructuredJsonDeltaParserTest,TextCandidatesExecutorTest,BillingPropertiesTest package
shasum -a 256 "target/$jar"
python3 -B dev/x03.py
python3 -B dev/x03.py --upgrade
python3 -B -m unittest discover -s dev -p 'test_*.py'
api=docs/openapi/platform-v1.json
python3 -B dev/check-openapi.py "$api" --baseline "$base/$api"
shasum -a 256 -c docs/phase4/x03/files.sha256
git diff --check
```
