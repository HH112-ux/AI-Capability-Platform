# X01 智能问数验收 · 工作项 51

2026-12-28，`HH112-ux/phase4-x01`，HEAD `dea48c0cb7862861d5970960fe996ca158f0d017`，未提交。当前 HEAD 早于三期。只读复制 [三期联合候选](../../phase3/full-integration.md) 工作树中 601 个现存跟踪及未忽略文件，移除旧 HEAD 多出的 runtime/OutputValidationService.java。复制时联合清单 49 项通过。[增量清单](files.sha256) 以三期工作树为对照，涵盖 X01 变更及本报告，排除清单自身。整合时合并进度并从联合服务重建 OpenAPI。

[接口、口径与隔离契约](../../x01-contract.md) · [标注问题及断言](../../../dev/x01.py) · [实现](../../../src/main/java/io/github/hh112ux/platform/analytics)

## 构建与结果

JDK 25.0.2，PostgreSQL 16.15，Python 3.15.0。均为离线构建，沿用 0.4.0-beta.2 版本号。

| 对象 | SHA-256 |
| --- | --- |
| 从三期原始源码本地重建的 V24 JAR，与原验收一致 | `3c25131411ef2fac15979c3c43755860c5e18859440e14c98c2462adf5df2284` |
| X01 单一被测 JAR | `990c200d96a2af5bd0b14db50aadbab8328c806ef9b6eef60857917e5b3f3a79` |
| X01 OpenAPI | `b9ec3aef703d5b7e9cd05489f34af8693028f232aed8dd5f2156c7bd3ddbc33e` |

| 测试 | 最终结果 |
| --- | --- |
| 空库 | V1–V24 依次成功。最后一道标注题 queryId 为 `bda2430d-f47d-43f1-a11f-a70748f4520c`。 |
| 已有 V24 | 旧 JAR 建库，写入两项 W02 授权，关闭 JVM，再启 X01。保留两条有效授权，无新迁移或失败。最后一道 queryId 为 `f6a43aa0-7a2e-4a53-8c3b-784e88ee46e1`。 |
| 两库逐题核数 | 每库 8/8。全量 4 单、235 元。华东前两日两种请求均为 200.01 元，首日华北 29.99 元。取消及退款各有零匹配用例，华北共 2 单。逐题比对完整计划、口径版本、单位、来源、UTC 时点、用量和持久化回执。 |
| 两库隔离 | 无身份 401。缺 scope、跨应用、停用主体 403。另一活跃租户同名应用、另一应用自身、未授权金额两种问法及未知指标 404。受限目录无金额。 |
| 两库输入 | 各 17 类 400，覆盖 DDL、DML、中文写入、拼接、额外字段、越界或非规范日期、混合问法、伪造租户、超长等。单测另含重复键、尾随 JSON、数值溢出。 |
| 两库预算与审计 | 单次、租户、应用、日限均可独立阻断。8 次成功消耗 96，日限 108，8 个线程发起 12 个请求，仅 1 笔成功，11 笔 429，换主体仍拒绝。每库共 15 笔预算拒绝，无拒绝用量，成功累计 108 模拟微单位，0 token，费用 UNKNOWN。无 Run 账本条目、问题原文或结果入审计。 |
| 工程 | Maven 12 项通过，零失败、错误、跳过。Python 94 项通过。P02 导出及独立快照比对通过，按 Jackson 3 默认格式化后逐字节一致。与三期契约兼容性检查通过，77 操作、72 路径、98 schema。JAR 内 24 个迁移与本地及三期源码一致。 |

首轮之后收紧结构化日期格式，预算等待结束时再核验身份，并增加停用主体断言。最终双库重新执行。最终 P02 首次启动时固定端口占用，改用动态回环端口运行原夹具。未操作其他服务。git diff --check 通过。Gitleaks 8.30.1 对跟踪和未忽略文件的临时副本执行 dir --redact 扫描，未发现泄漏。

## 本地复演

从仓库根目录运行。需要已缓存的 Wrapper 与 Maven 依赖、Python cryptography、隔离 PostgreSQL 工具和同级三期参考区。请使用干净的 target/x01/v24 构建目录，串行打包。升级脚本校验旧包摘要，防止误用新包模拟旧版本。

```bash
set -eu
umask 077
export JAVA_HOME=$(/usr/libexec/java_home -v 25)
export PATH="$JAVA_HOME/bin:/opt/homebrew/opt/postgresql@16/bin:$PATH"
unset PLATFORM_UPDATE_OPENAPI
ref=../phase3-full-integration
shasum -a 256 -c docs/phase4/x01/files.sha256
mkdir -p target/x01/v24/src
cp "$ref/pom.xml" target/x01/v24/
cp -R "$ref/src/main" target/x01/v24/src/
./mvnw -o -B -ntp -f target/x01/v24/pom.xml -DskipTests package
./mvnw -o -B -ntp -Dtest='QueryPlannerTest,Workflow*Test,WorkerServiceTest,JsonSchemaServiceTest' package
shasum -a 256 target/*.jar >target/x01/jar.sha256
python3 -B dev/x01.py
python3 -B dev/x01.py --upgrade
python3 -B -c 'import sys
sys.path.insert(0,"dev")
from x01 import fixture, free_port
fixture.API_PORT, fixture.DB_PORT = free_port(), free_port()
fixture.main()'
api=docs/openapi/platform-v1.json
python3 -B dev/check-openapi.py "$api" --baseline "$ref/$api"
python3 -B -m unittest discover -s dev -p 'test_*.py'
shasum -a 256 -c target/x01/jar.sha256
git diff --check
```

## 边界与清理

快照为合成数据，默认关闭。无真实数据源、模型、外网、账单或生产身份。仅验证限定中文语法和两项指标。日限依赖保留当日审计记录，模拟用量与真实 Run 结算分开。未做发布级容器全量、生产性能或多实例故障演练。测试使用回环临时签发器、JWT、API 和 PostgreSQL，结束后退出并删除临时目录，示例 ID 仅供本轮定位。未提交、推送、合并或部署。
