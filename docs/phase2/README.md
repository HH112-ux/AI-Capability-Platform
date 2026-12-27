# v0.4.0-beta.2 合成场景复演

- K01 对照标识符检索、原文引用、撤权和版本变化。固定小样的结果仅用于回归。
- K02 复演图片 PDF 的页码引用、失败和重试。macOS Vision 默认关闭。可在本地运行 `mkdir -p target/k02 && swiftc dev/k02/vision.swift -o target/k02/vision`，在异步进程设置 `--platform.ingestion.enabled=true --platform.knowledge.parser.ocr-executable="$PWD/target/k02/vision" --platform.knowledge.parser.timeout=60s`，解析 socket 留空。Linux 仅复演文本解析、图片 PDF 拒绝与缺失识别器降级。
- K03 模拟主路由、停用、回退和中断，后台只读。未连接真实供应商。
- K04 用合成应用对比提示词版本，复核、晋级并回滚。交互时使用页内重新读取，浏览器刷新后需重启演示。人工结论与自动分独立。

## 从独立源码复演

仅在隔离机、空库、回环地址、合成数据及无真实服务配置下运行。使用[一期环境](../beta.md)，另需 macOS Vision、Swift 和中文字体。参考环境为 macOS 27.2.1 arm64、JDK 25.0.2、Swift 6.4.2、PostgreSQL 16.15 和 Testcontainers PostgreSQL 18.6、Python 3.15、Node 22.23.4、本机 Chrome。先备齐 Maven Wrapper、依赖、dependency-plugin 3.10.0、Playwright 及镜像缓存。专用 Docker 实例须已就绪，显式指定 DOCKER_HOST，避免连接默认实例。没有 Docker 时 Testcontainers 可能跳过，务必核对总数。

```bash
set -e
export JAVA_HOME="$(/usr/libexec/java_home -v 25)"
export PATH="$JAVA_HOME/bin:$PATH"
# 在单独源码副本运行，clean 会清空 target
bash dev/phase2/verify-macos.sh
./scripts/generate-compliance.sh --check
python3 -B -m unittest discover -s dev -p 'test_*.py'
bash dev/phase2/linux.sh
bash dev/k01-replay.sh
bash dev/k02/replay.sh
JAVA_TOOL_OPTIONS=-Dplatform.knowledge.k01-enabled=true bash dev/k02/replay.sh
sh dev/k03-replay.sh
python3 -B dev/check-k03.py
npm install --offline --prefix target/k04 --ignore-scripts --no-fund --no-audit playwright-core@1.58.2
NODE_PATH="$PWD/target/k04/node_modules" node dev/phase2/navigation.cjs
python3 -B dev/k04/test_compare.py
python3 -B dev/k04/replay.py
```

常规默认构建另跑 `./mvnw -o -B -ntp clean verify`，在任何专项前执行。K01 全量历史重放要求仓库根 .git 含基线对象；纯源码包只执行关闭及开启组。K03 命令只编译主程序与独立入口。手动运行 `python3 -B dev/f01.py --port 0 --k03`，从任务进入管理，即可查阅报告、返回管理或展开独立提示词复演说明。K04 交互模式另运行 `python3 -B dev/k04/replay.py --inspect`。一期浏览器回归依照 beta.md 安装 target/f07 依赖，每次给两个脚本不同且未用过的标签。禁止跨库复用回执。

## 停用及交接

- K01 不设置 `platform.knowledge.k01-enabled` 即关闭质量调整。回答前复核继续生效。K02 清空 `platform.knowledge.parser.ocr-executable` 并重启异步进程，既有可读扫描修订仍可按权限查页。仅支持受信任的本地可执行文件，禁止接收外部上传，不自动重扫。
- K03 停服务并去除 `--k03` 重启。K04 关闭专用窗口并结束脚本。业务回滚生成新修订并保留记录。代码整体回退使用基线独立检出和新空库，丢弃本轮合成库。不在原数据库上降级。

真实语料、生产身份、全链 JWT、实际模型效果及费用、存量迁移、物理删除和生产环境均未验证。
