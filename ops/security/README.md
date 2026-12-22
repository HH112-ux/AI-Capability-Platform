# 文件扫描与解析隔离

本目录提供解析器与文件扫描器的生产参考配置。代码边界之外，部署平台仍需在目标 Linux 主机完成内核策略加载、容器运行验证、镜像刷新、日志采集、容量压测和告警接入。

## 组件

| 文件 | 作用 |
|---|---|
| `../../compose.parser.yaml`、`parser-seccomp.json` | 为无网络解析容器启用自定义 seccomp，并设置非 root、只读根文件系统、丢弃全部能力、CPU、内存、PID 与临时目录限制 |
| `apparmor/ai-capability-platform-parser`、`../../compose.parser-apparmor.yaml` | Linux 主机 AppArmor 默认拒绝 profile，进一步限制可执行文件、设备、挂载和 ptrace |
| `clamd/Dockerfile`、`clamd/clamd.conf`、`../../compose.clamd-container.yaml` | 以真实 ClamAV 引擎和官方 CVD 特征库扫描上传，容器无网络、非 root、只读根文件系统、丢弃全部能力并限制资源 |

解析器的自定义 seccomp 已包含在 `compose.parser.yaml` 中。AppArmor 需要由目标 Linux 主机管理员安装并加载。ClamAV 镜像必须使用经批准并固定摘要的基础镜像构建，不能直接使用可变标签作为生产制品。

## 解析器部署与 AppArmor

只启用 seccomp 与容器边界：

```bash
docker compose -f compose.yaml -f compose.parser.yaml up -d --build
```

在 Ubuntu 24.04、AppArmor 4.0.1 目标主机上叠加 AppArmor：

```bash
sudo install -m 644 ops/security/apparmor/ai-capability-platform-parser \
  /etc/apparmor.d/ai-capability-platform-parser
sudo apparmor_parser -r /etc/apparmor.d/ai-capability-platform-parser
sudo aa-status | grep ai-capability-platform-parser
docker compose -f compose.yaml -f compose.parser.yaml -f compose.parser-apparmor.yaml up -d --build
```

容器启动后应核对 `docker inspect` 中 `AppArmorProfile` 与 `SecurityOpt` 同时包含目标 profile，解析容器必须保持 enforce 模式。AppArmor 未加载、内核未启用或容器运行时忽略该策略时不能宣称具备内核级隔离。

卸载参考 profile：

```bash
docker compose -f compose.yaml -f compose.parser.yaml -f compose.parser-apparmor.yaml down
sudo apparmor_parser -R /etc/apparmor.d/ai-capability-platform-parser
sudo rm /etc/apparmor.d/ai-capability-platform-parser
```

profile 只允许 JRE、应用 JAR、动态库、只读系统信息、私有解析套接字与禁执行临时目录，未列入白名单的可执行文件、挂载、ptrace 和网络操作由 seccomp 或 AppArmor 拒绝。JVM 版本、基础镜像路径或解析器启动参数变化后必须重新验证 profile，不能假设文件路径保持兼容。

## ClamAV 构建与特征库刷新

使用组织安全流水线固定的官方镜像摘要构建本地扫描镜像：

```bash
docker build --pull=false \
  --build-arg CLAMAV_BASE=clamav/clamav@sha256:<approved-digest> \
  -t ai-capability-platform-clamd:<release> ops/security/clamd
```

`CLAMAV_BASE` 决定镜像内的 ClamAV 版本和 CVD 特征库。镜像中的 `clamd` 直接启动并读取内置特征库。容器以非 root、只读根文件系统、无网络运行，因此不运行 freshclam 守护进程，也不声称具备自动特征库更新能力。日志写入独立命名卷 `/var/log/clamav`，配置了 16 MiB 单文件上限与轮转。

当前 Compose 覆盖配置默认按官方镜像支持范围使用 `linux/amd64`。目标主机为其他架构或采用跨架构仿真时，需显式设置 `CLAMAV_PLATFORM`，并在容量与延迟验收中记录实际架构和性能，不能把本地功能演练等同于生产容量证明。

生产刷新由受控流水线执行以下流程。

1. 按组织频率和漏洞响应要求获取新的官方基础镜像摘要。建议至少每日检查，并在关键漏洞公告后立即评估。
2. 核对上游发布与镜像摘要，使用固定摘要重建本地扫描镜像，生成可追溯 SBOM 并执行漏洞扫描和签名。
3. 在隔离环境启动新镜像，记录 `clamdscan --version`、CVD 文件名与更新时间，验证干净文件放行和运行时构造的 EICAR 样本被拒绝。
4. 使用新镜像摘要替换运行容器，确认 `clamdscan --ping` 健康检查、`knowledge_scan_*` 指标、API 上传与日志记录正常，同时保留上一版已批准镜像用于回滚。
5. 将当前镜像摘要、CVD 版本与更新时间写入发布记录。特征库超过批准时效时触发告警和应急刷新。

宿主安装的 clamd 应使用操作系统维护的 `freshclam` 更新服务和受监督的重载流程。宿主守护进程和容器均须使用 UTC，ClamAV 的 VERSION 时间没有时区。Compose 两种扫描覆盖文件都将 `PLATFORM_KNOWLEDGE_SCAN_MAXIMUM_SIGNATURE_AGE` 传给 API 与 Worker，默认 72 小时，有效范围 1 秒至 7 天。直接部署使用 `platform.knowledge.scan.maximum-signature-age`。

扫描器在同一 Unix 套接字会话中先请求 VERSION，仅在时间有效时传送内容，返回结果时再次核对时间。版本无法解析、未来时间、库过期、扫描中断均拒绝上传，返回 503 且不写入知识库。监控 `knowledge_scan_signature_rejected_total` 的 invalid、future、expired 标签及扫描不可用告警。该检查在请求时触发，空闲期间还需由刷新流水线独立检查时效。

在独立构建环境运行以下刷新步骤。源为已批准的加固扫描镜像摘要，输出使用每次构建独有的临时标签，不挂载服务中的数据库卷。

```bash
docker build --no-cache --platform linux/amd64 --build-arg CLAMD_IMAGE="$APPROVED_SCANNER" \
  -f ops/security/clamd/refresh.Dockerfile -t "$NEW_SCANNER" ops/security/clamd &&
python3 dev/check-clamd.py --image "$CANDIDATE" --clamd-image "$NEW_SCANNER"
python3 dev/check-clamd.py --image "$CANDIDATE" --clamd-image "$EXPIRED_FIXTURE" --expect-expired
```

流水线单独检查每步退出码。更新失败、版本倒退、超龄或正向演练失败时阻断替换并告警，旧库仅可在时效内继续服务。负向用例要求已过期的独立镜像，验证干净文件也会被拒绝。用 `--network=none` 且禁用缓存重新构建可验证更新失败路径。正式替换须使用已验签的摘要。隔离实验没有安装宿主定时服务。

## 演练入口

```bash
# 解析器 seccomp、AppArmor、压缩炸弹、条目与文本上限、槽位耗尽和停机恢复
python3 dev/check-file-hardening.py \
  --image ai-capability-platform-api:<release>

# 真实 clamd、官方特征库、EICAR、无写入、停机恢复、指标和容器限额
python3 dev/check-clamd.py \
  --image ai-capability-platform-api:<release> \
  --clamd-image ai-capability-platform-clamd:<release>

# 原有错误文件、解析器停机无写入、恢复检索冒烟
python3 dev/check-parser.py ai-capability-platform-api:<release>
```

演练脚本使用临时 Compose 项目、独立网络与卷、动态回环端口和随机数据库口令，不读取 `.env` 或真实凭据，退出时清理临时资源。EICAR 在运行期由分段拼接生成，仓库不保存完整测试特征串。

## 验证边界

本地演练已覆盖自定义 seccomp 拒绝 AF_INET、真实 AppArmor 拒绝未列入白名单的可执行文件、Markdown/DOCX/PDF 正常解析、压缩炸弹与资源耗尽输入、并发槽位耗尽、解析器与 clamd 停机 fail-closed、恢复和指标导出。这些结果只对证据中记录的提交、镜像和内核有效。

目标环境仍需验收内核与容器运行时版本组合、生产流量下的 CPU/内存/延迟与积压、宿主或注册表级特征库刷新链路、集中日志与告警路由、真实恶意样本集、持续攻击测试和最终发布候选的全量演练。
