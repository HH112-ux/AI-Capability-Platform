# v0.4.0-beta.4 本地复演

四期增加[智能问数](x01-contract.md)、[音频分段](x02-contract.md)及[vLLM 路由](x03-contract.md)。问数限合成订单快照与白名单，分段使用离线桩，路由仅用回环模拟验证。参见[联合验收与复演](phase4/full-integration.md)。沿用 beta.3 的 24 个迁移。

试用暂停。三期包含[画布与审批](phase3/README.md)、[条件与并行分支](w03-contract.md)和[多步骤 Agent](w04-contract.md)。参见[联合候选复演](phase3/full-integration.md)。审批限顺序工作流，图分支限单能力步骤。模型、OCR、费用与身份均以合成夹具验证，未验证真实环境和移动真机。

回退时先停止本地服务并销毁隔离库，再独立检出 `v0.4.0-beta.3`，使用对应 JAR 和新空库或升级前 V24 快照。不要用旧程序连接已由新版写入的库或手工改写迁移历史。

[二期复演与停用步骤](phase2/README.md)包括检索、扫描件、模拟路由与提示词对比。

本预发布面向开发者，使用隔离空库和合成数据。后台和复演脚本随源码分发，服务端 JAR 单独发布。正式版为 v0.3.0。请在隔离开发机上运行，避免转发回环端口或使用真实输入、身份和账单。

## 从本仓库构建

示例环境为 macOS、JDK 25（Maven toolchain）、Docker、Python 3.11+ 和 cryptography、PostgreSQL 16 命令行及 pgcrypto、OpenSSL、Node 22、Chrome。将 initdb、pg_ctl、psql 和 createdb 放入 PATH。完整 Java 验证通过 Testcontainers 使用 PostgreSQL 18.6，浏览器和 Python 用例创建独立本机库。首次构建需获取依赖。请从仓库根目录执行，保留 Python 断言。

```bash
export JAVA_HOME="$(/usr/libexec/java_home -v 25)"
export PATH="$JAVA_HOME/bin:$PATH"
./mvnw -B -ntp clean verify
./scripts/generate-compliance.sh --check
python3 -B -m unittest discover -s dev -p 'test_*.py'
npm install --prefix target/f07 --ignore-scripts --no-fund --no-audit playwright-core@1.58.2
python3 -B dev/f07/replay.py demo
python3 -B dev/f07-apps/launch.py delegated
```

运行标签须未使用。每次复演生成本轮 target/f07 子目录。执行 clean 会清空本地构建与演示输出。浏览器使用本机 Chrome，默认自动关闭。在第一条复演命令末尾加 `--inspect` 可停留查看 127.0.0.1:18772，回车结束。第二条加 `--manual` 可在不同身份的独立窗口限时查看。指定新应用可加 `--application 91-store-demo`。测试令牌由回环发行方签发，登记应用不会签发身份。

## 覆盖范围

| 工作 | 对照及复演 |
|---|---|
| P01–P03 | 在独立终端运行 `dev/p01-local.sh`，健康检查就绪后执行 `python3 -B dev/check-p01.py`，结束时按 Ctrl+C。P02 和 P03 分别覆盖应用登记、启停与审计，以及获准部署与绑定修订。 |
| P04–P06 | [看板](dashboard-contract.md)、账本、未知费用、预算及冲突、异常日志净化、[OpenAPI](openapi/platform-v1.json)、JWT 新任务及回滚旧快照、损坏 PDF 失败与重试。 |
| F01–F02 | 提交生成和提取、幂等重试、任务回查、进度与续读、取消及校验提示。可另运行 `python3 -B dev/f01.py --api-port 18081` 连接本机 P01。 |
| F03–F05 | 应用与版本管理、提示词候选隔离评测、回滚、知识上传、检索与引用、撤权后重查。 |
| F06–F07 | `python3 -B dev/f06.py` 在 18682 提供用量、预算、看板和导航，加 `--archive` 在 18684 查看只读历史夹具。上方两个 F07 命令分别复演开发桩整链和独立测试 JWT 入口。 |
| A01 | [集成对照](integration-map.tsv)保留画像、文案、结构化流和日志处理涉及的源码、测试与契约路径。shared 表示沿用来源，combined 表示组合处理，reconciled 表示最终协调版本。摘要以本版文件为准。 |
| A02–A04 | 45 个合成样本检查四种文案长度和画像规则，按编号续审、重复判定冲突与只读导出，再验证生成、提取、课程画像 B、三条文案候选 B2 以及事件续读。A03 读取本次 A02 结果。 |

```bash
for name in p02 p03 p04 dashboard p05 p06 p06-f05; do
  python3 -B "dev/check-$name.py" || exit 1
done
python3 -B dev/a02/replay.py && python3 -B dev/a03/replay.py
python3 -B dev/a04/replay.py --check-openapi
```

开发桩演示使用预配应用和本机固定响应。B/B2 由脚本提交，浏览器展示校验后的本库快照。错误长度须以 OUTPUT_INVALID 终止且无成功输出。JWT 演示仅覆盖已预置独立委托的应用、生成与提取、任务归属、停用恢复及查账权限。未委托应用即使启用也不得调用。未验证真实独立委托流程、生产登录或全链 JWT。

## 限制和回退

- **禁止跨库复用 B/B2 回执、哈希或任务 ID。** 不同库初始化可能产生不同绑定哈希。每次从当前库重新查询部署、版本、修订与回执，禁止导入旧值。该限制依靠复演流程执行，底层哈希差异未修复。
- V17–V21 涉及对象存储、异步入库、能力契约、流游标和评审。仅用新库，停止演示后丢弃演示库。回到正式版时使用独立的原版数据库或升级前备份。禁止用旧服务直接连接已迁移的库。
- 动态 OpenAPI 默认可匿名读取，可通过 PLATFORM_OPENAPI_ENABLED=false 关闭。合成上传演示关闭扫描，不可接收外部文件。使用本地桩的估算量、未知费用和固定样本不得作为质量或成本承诺。
- 结构化交错仅覆盖消费端合成回放。未验证真实产品、IdP、外部模型、实际语料和账单、目标扫描及监控、历史任务恢复、物理删除、存量升级和容量长稳。未发布容器镜像或生产签名。
