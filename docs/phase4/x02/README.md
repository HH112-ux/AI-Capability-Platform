# X02 离线音频分段验收

2026-12-28，工作项 52，分支 `HH112-ux/phase4-x02`。详见[接口与安全边界](../../x02-contract.md)。工作树 HEAD 为 `dea48c0`，只读复制[三期联合候选](../../phase3/full-integration.md)的受版本控制及未忽略文件，基础为 `e2ecbd1` 加 W01–W04。与 HEAD 直接比较包含基线演进。[清单](files.sha256)按三期联合候选的实际文件逐字节比较，只列 X02 差异，不含清单本身。集成时合并进度章节并从联合控制器重新生成 OpenAPI，避免覆盖其他分支内容。

## 本地证据

JDK 25.0.2、PostgreSQL 16.15、Python 3.15.0。沿用基线构建名，测试 JAR SHA-256 为 `8f5e6900d93da46a3e9dda04e240510809365040713b1374d1cfaba00f8719c1`。未提交、推送、合并、发布或部署。

| 检查 | 结果 |
| --- | --- |
| Maven 离线 package | PCM、扫描、Worker、Schema、预算和失败日志专项 22 项通过，零失败、错误、跳过 |
| 隔离空库 | V1–V24 连续成功，示例 Run `af129a2e-3a55-4425-9774-e4f0bd26f3cd` |
| 已有 V24 | 先核对旧 JAR 哈希 `3c25131411ef2fac15979c3c43755860c5e18859440e14c98c2462adf5df2284`，旧进程建库和知识空间后退出。新进程启动后空间一致，仍为 V24，无迁移。示例 Run `51490975-5544-4a0d-90c3-86f53bdb7fbb` |
| Python | unittest 94 项通过，另跑 X02 两种模式与 P02 |
| OpenAPI | P02 实时快照生成和独立复跑比对通过，check-openapi 相对联合候选通过。77 个操作、72 条路径、91 个 schema，新增两个操作和 AudioSample。快照 SHA-256 为 `eb5cef56e9bacb12fa5dbf6909ed9d7bc48c142a5f96becec49b3f8e0408fb5a` |

两库均验证以下行为。

- 拒绝伪 MIME、路径、扩展名、空内容、坏头、截断、尾随数据、超限与无权上传，未增加对象。无权或非法输入未创建 Run。
- 合成 WAV 共 20044 字节。前 1000 毫秒静音，末尾 250 毫秒峰值 32768。输出精确匹配摘要和时间区间。同键复用 Run，仅一笔预留和一笔模拟结算，金额 2，真实价格 UNKNOWN。登记、受理、完成审计均存在。
- 跨应用、跨租户、缺 scope、主体停用均被阻断。撤销读者与逻辑删除后，原件、元数据、Run、SSE 和重放均不可读，列表过滤。重建同源文档无法复活旧结果。单独改坏临时库对象字节后，摘要校验阻断执行。
- 禁用 Worker 时排队并撤销 ACL，再重启 Worker。任务失败，未写输出。首次脚本误期望 RELEASE，经核对 RunRepository 的失败结算路径，修正为检查零额 SETTLEMENT 后双库通过。
- 测试使用回环临时签发器和本地数据库。日志未发现测试令牌或数据库密码。进程、临时目录和临时身份均已清理，以上 Run ID 只作记录。

## 复演

在工作树根目录运行。需已缓存 Maven 依赖、Python cryptography 和带指定 JAR 的只读联合候选。P02 使用 18092 与 15492 回环端口，X02 自动选择临时端口。

```bash
set -eu
umask 077
export JAVA_HOME=$(/usr/libexec/java_home -v 25)
export PATH="$JAVA_HOME/bin:/opt/homebrew/opt/postgresql@16/bin:$PATH"
unset PLATFORM_UPDATE_OPENAPI
shasum -a 256 -c docs/phase4/x02/files.sha256
./mvnw -o -B -ntp -Dtest='PcmWaveTest,KnowledgeFileScannerTest,WorkerServiceTest,JsonSchemaServiceTest,BillingPropertiesTest,RunServiceLoggingTest' package
python3 -B dev/x02.py
python3 -B dev/x02.py --upgrade-from ../phase3-full-integration
python3 -B dev/check-p02.py
python3 -B dev/check-openapi.py docs/openapi/platform-v1.json --baseline ../phase3-full-integration/docs/openapi/platform-v1.json
python3 -B -m unittest discover -s dev -p 'test_*.py'
git diff --check
```

未跑全量 Maven/Testcontainers、真实外部存储、真实模型或供应商价格验证。只验收本地离线分段和逻辑删除，未测试物理清除、生产规模并发或跨四期分支联合构建。后续集成时重新执行权限、账本与契约回归。
