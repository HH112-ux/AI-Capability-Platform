# 目标环境预检与参考部署清单

`dev/check-target-preflight.py` 提供无密的目标环境描述清单校验、生产弱配置拒绝检查、秘密注入与日志泄露检查，以及按目标拓扑生成的参考部署清单。工具不读取或输出任何秘密值，不连接目标环境，也不授予生产发布权。目标环境实测与 P1 至 P8 负责人结论仍按 [目标验收模板](target-verification.md) 分别记录。

## 目标环境描述清单

模板位于 `dev/fixtures/target-environment.example.json`，示例分类为 `example_template`。直接使用模板运行会被 `classification_must_be_target_environment` 拒绝；目标环境必须复制模板并替换全部参数、负责人、提交与授权引用后再执行。

```bash
python3 -B dev/check-target-preflight.py manifest \
  --manifest "$TARGET_MANIFEST" \
  --output-dir "$NEW_PREFLIGHT_DIRECTORY" \
  --secret-file "$PRIVATE_RUNTIME_ENV" \
  --log-file "$CAPTURED_STARTUP_LOG"
```

输出目录必须不存在。成功时写入 `preflight-report.json`、`preflight-report.md` 与 `deployment-plan.json`，报告绑定输入清单 SHA-256、提交、配置版本、环境标签、采集 UTC 时间、阻断项与提示。`--secret-file` 与 `--log-file` 为可选参数；目标放行评审应提供两者并核对输出不含任何秘密原值。

校验域与主要失败关闭条件：

| 域 | 校验内容与拒绝条件 |
|---|---|
| 元数据 | `schemaVersion: 1`、`classification: target_environment`、40 位小写提交、配置版本、UTC 采集时间、负责人与复核人均存在且互不相同 |
| 计算规格 | `x86_64` 或 `arm64`；API 与 Worker 各至少 2 节点，每节点至少 2 vCPU 与 2048 MiB；计划峰值 CPU 不超过 70%、内存不超过 75%；并行 Run、解析并发/堆/超时、扫描并发/超时与 Worker 轮询参数在支持范围内 |
| 数据库 | PostgreSQL 18.6 及以上、pgvector 0.8.4 及以上；TLS、WAL 归档、PITR、加密备份、保留期 7 至 3650 天；API 与 Worker 连接池至少 4；`节点数×池大小 + 20` 预留不得超过最大连接数；恢复演练若记录，必须满足批准 RPO/RTO 且保留撤权与决定对账 |
| 磁盘 | 数据库、备份、日志、解析临时卷最小容量与至少 20% 可用空间；数据库按日增长量计算不得在 90 天内写满 |
| 网络 | 出站默认拒绝；入口仅 HTTPS 且来源 CIDR 非 `0.0.0.0/0`；TLS 最低 1.2；DNS 可解析、NTP 同步、最大时钟偏差 30 秒；出站白名单禁止通配符主机并覆盖模型、身份、监控、KMS 与异地存储 |
| 模型端点 | 必须同时描述 DeepSeek 与本地 Ollama；非回环 HTTPS 端点、默认与备用模型在允许列表内、上下文与限流参数合理、重试退避有界；云端模型必须批准数据出域并配置正输入/输出费率；本地 Ollama 禁止 `:cloud`/`-cloud` 模型且不得要求出域；零价本地模型必须确认零价；语料来源、快照、批准引用与授权时间必填 |
| 身份提供方 | 非回环 HTTPS issuer 与受众；令牌寿命 1 至 60 分钟；JWKS 轮换不超过 30 天；签名撤权 Webhook 路径、`HMAC-SHA256`、活动与上一轮密钥标识互异；传播预算 1 至 60 秒，记录的实测传播不得超过预算；测试身份与审批分离已准备 |
| 监控 | Prometheus 为 HTTPS 根地址、抓取间隔 5 至 30 秒、保留至少 15 天、独立监控作用域、非明文令牌交付、启用四类延迟直方图桶且升序并覆盖默认最高桶；Alertmanager 配置接收器、规则文件、值班轮换、去重、静默与升级策略 |
| KMS/HSM | 硬件密钥、双人控制、审计、允许的签名算法、密钥轮换不超过 90 天、备份加密密钥引用、Rekor 透明日志或带批准引用的离线策略 |
| 异地存储 | 非回环 HTTPS 端点、异地与主区域不同、版本化、跨区域复制、对象锁与允许的锁模式、保留期 7 至 3650 天、KMS/客户托管加密；批准 RPO/RTO 必须为正；恢复演练若记录，必须保留连续 WAL、撤权与身份决定对账 |
| 秘密 | 固定逻辑绑定齐全且注入方式匹配；运行期环境变量绑定必须列明环境键；`present: true`；所有者、轮换周期与未过期的 UTC 轮换时间；挂载文件模式仅接受 `0400`/`0600`；Agent 交付需声明提供方；清单中出现明文秘密字段或密钥形态字符串直接阻断 |

`dev/fixtures/target-environment.example.json` 的示例值仅用于演示字段结构，不代表任何真实目标环境或已批准参数。示例中的提交、端点、预算、费率与负责人必须由目标团队替换。

## 生产弱配置拒绝检查

`config` 子命令校验受控运行环境注入的生产环境文件，对应 Java `ProductionConfigurationValidator`、属性绑定范围与观测间隔约束，并对配置中的秘密值做日志泄露扫描。输出只包含失败代码与配置键，不包含任何配置值或秘密值。

```bash
python3 -B dev/check-target-preflight.py config \
  --env-file "$PRIVATE_PRODUCTION_ENV" \
  --role api \
  --log-file "$CAPTURED_STARTUP_LOG" \
  --output-dir "$NEW_CONFIG_CHECK_DIRECTORY"
```

`--role` 可取 `api` 或 `worker`。`worker` 角色额外要求 `PLATFORM_RUNTIME_WORKER_ENABLED` 不为 `false`。检查覆盖：

- 环境必须为 `production`、安全模式必须为 `jwt`、issuer 必须为非回环 HTTPS、受众非空、CORS 仅允许空列表或非回环 HTTPS 来源。
- 模型模式不得为 `stub`；云端模式要求非空且非占位的 API Key 与 HTTPS 基础地址；默认与备用模型必须在允许列表内；本地 Ollama 拒绝云端模型。
- 每个允许的云端模型都必须有全局或按模型配置的正输入/输出费率，费率格式与重复项严格校验；计费币种三位字母。
- 向量模式拒绝 `stub`，OpenAI 向量要求密钥与 HTTPS 端点，本地 Ollama 向量拒绝密钥与云端模型。
- 文件扫描必须为 `clamd` 且套接字为绝对路径、超时与并发在范围内、特征库最大年龄 1 秒至 7 天；解析器套接字必填且为绝对路径，超时、并发与堆限制在范围内；工具主机禁止通配符；数据库连接池至少 4。
- 模型超时、重试次数、退避、并发；观测心跳、失联阈值、刷新间隔与保留期的范围及相互关系；`PLATFORM_KNOWLEDGE_SCAN_MAXIMUM_SIGNATURE_AGE` 与 Compose 传播键保持一致。
- 私有环境文件必须是常规文件、非符号链接、权限不含组或其他用户位且不超过 64 KiB。占位符秘密值直接阻断；日志文件中出现任一秘密原值时只报告对应配置键名，不报告原值。

## 参考部署清单

`manifest` 子命令同时生成 `deployment-plan.json`，按目标清单给出参考拓扑：API 与 Worker 副本规格和连接池、HTTPS 入口与探针路径、无 HTTP 监听的 Worker、数据库与 pgvector 版本、独立解析器和 clamd 容器边界、监控规则数量与 Alertmanager、WAL/异地备份参数、连接预算与余量、API 与 Worker 环境模板、模型评测拓扑、不含值的秘密绑定与 P1 至 P8 后续验证队列。

环境模板只包含非秘密生产配置，从清单中的模型端点、费率、运行参数与监控约束派生，API 与 Worker 共享生产配置但分别设置连接池、Worker 启用与 Web 应用类型。秘密仅以绑定名称列出并标记 `valueIncluded: false`。连接预算按 `API 副本数 × API 池 + Worker 副本数 × Worker 池 + 20 预留` 计算，超出数据库最大连接数时预检失败。

## 验证与边界

分支 `codex/v0.3-target-preflight` 上 Python 契约测试 24 项通过，覆盖示例模板拒绝、十个校验域的正反例、连接预算、部署清单确定性与无密输出、生产弱配置拒绝、私有文件权限、占位秘密拒绝、日志泄露检测及命令行端到端输出不泄露秘密值。生产启动阶段仍以 Java `ProductionConfigurationValidator` 为核心拒绝入口，Python 工具用于部署前预检和清单绑定，不替代启动时校验。

未验证范围：工具不执行 DNS/TLS/数据库登录/KMS 或对象存储的主动网络探测，清单参数来自目标团队声明并需在目标环境部署与演练中证实；不包含真实 IdP、模型账单、目标容量、长稳、告警值班、异地恢复、内核文件安全或正式签名信任根证据。目标预检通过仅表示描述清单参数完整且未发现弱配置，P1 至 P8 的实测验收、具名负责人评审与发布授权仍需分别完成。
