# 第四阶段联合候选验收 · 工作项 53

2026-12-28，分支 `HH112-ux/phase4-full-integration`，未提交工作树。**离线联合回归通过**。六个 X 场景均使用同一个联合 JAR，每项分别从空库和原版三期 JAR 初始化的 V24 库开始。共 24 个迁移文件，未增加 V25。未提交、推送、合并、部署或发布。

## 交付与来源

| 对象 | SHA-256 |
| --- | --- |
| 联合 `target/ai-capability-platform-0.4.0-beta.2.jar` | `9678bbd9028554d4cf8ec0b571bdfeb554cc75363c756b55f8d205194b425907` |
| [联合 OpenAPI](../openapi/platform-v1.json) | `e848b323b5e4abac5828d660dfb9508e6b1b6485918bc3b470ce8192784bf49f` |
| 原版三期 V24 JAR | `3c25131411ef2fac15979c3c43755860c5e18859440e14c98c2462adf5df2284` |

本区 HEAD `dea48c0cb7862861d5970960fe996ca158f0d017` 早于功能基线。只读承接[三期联合工作树](../phase3/full-integration.md)的 601 个现存跟踪及未忽略文件，基线为 `e2ecbd1` 加 W01–W04。移除旧 HEAD 多出的 `runtime/OutputValidationService.java`。未复制私人配置或构建目录，旧 JAR 单独复制到本区作对照。

核对[三期](../phase3/full-integration.sha256) 49 项，依次核对并叠加 [X03](x03/files.sha256) 8 项、[X01](x01/files.sha256) 10 项、[X02](x02/files.sha256) 12 项。来源清单在各自来源区校验。进度小节合并，契约从运行中的联合 JAR 重建。Java、SQL、测试与夹具均按来源保留。[本期清单](full-integration.sha256)只记录相对三期工作树的文件差异，含本报告与三份来源清单，排除自身及 target。共新增 26 个、修改 5 个、无删除，清单 31 项校验通过。与旧 HEAD 直接比较会包含基线演进。

## 双路径验收

每次使用独立的 PostgreSQL 临时集群。升级先核验旧包摘要，在旧 JVM 建库写入合成数据，关闭后用联合 JAR 连接同一库。两路径均按安装顺序核对 Flyway V1–V24 成功且无失败项。新旧包的 24 个 SQL 文件与两区源码按文件名和字节逐一相同。

| 场景 | 升级时保留的数据 | 空库与升级库均通过的断言 |
| --- | --- | --- |
| [X03 模型适配](x03/README.md) | 已完成的旧 Run 返回值完全一致 | 旧部署同批 2/3，新部署 3/3，费用估算分别为 72、144 模拟微单位。验证晋级、回滚、历史账本与审计。正常流成功，非法输出和流中断失败，取消传至上游，SSE 续传一致。禁用部署返回 503，禁用与备用部署均无调用。未定价样本 3/3，费用 UNKNOWN。 |
| [X01 智能问数](x01/README.md) | 两条 W02 授权仍有效，旧包无查询端点 | 各 8/8 核数通过，核对定义、来源、过滤条件、用量和审计。17 类非法参数、注入及写入请求均以 400 拒绝。验证应用与同名租户隔离、主体撤权、指标授权、请求与租户及应用预算。最后一份额度收到 12 次请求，1 次成功、11 次超限，日总量 108 模拟微单位。 |
| [X02 WAV](x02/README.md) | 旧知识空间完整保留 | 上传及摘要通过，0–1000 ms 静音，1000–1250 ms 信号峰值 32768。非法文件和越权上传无写入。同键复用 Run，仅一次预留和一次模拟结算，金额 2，真实价格 UNKNOWN。验证跨应用与租户、动态 ACL、主体停用、逻辑删除、历史与 SSE 过滤、同源重建、原件损坏。排队撤权后重启 Worker，任务失败、无输出、零额结算。 |

本轮示例标识仅供核对日志，临时库已经销毁。

| 记录 | 空库 | 原版 V24 升级库 |
| --- | --- | --- |
| X03 新部署评测 | `390e5156-518e-4e92-9459-2213d462e0a7` | `f1e29f0f-0fdf-417c-9a7c-e3e682e3e80f` |
| X01 第八条查询 | `e8e2454d-ab14-4a89-bca2-69df99127b14` | `c08ddd10-d63c-4cbd-b9ac-4f435f3a51cd` |
| X02 分段 Run | `9aee6122-22ca-47cd-99f2-645fe4beb5cb` | `f95890e6-cf72-499c-a909-1512b94d0a84` |

## 联合契约与回归

首次 X03 两种模式都在联合快照写入前启动，`check_contract()` 将实时契约与旧的 75 操作快照比较而失败。用 P02 导出最终 JAR 的 `/v3/api-docs`，按 OpenApiContractIntegrationTest 的 Jackson 3 格式生成快照后，保持同一 JAR 和全部断言，重新执行 X03 两种模式均通过。复演命令先比对快照再启动 X03。

- **OpenAPI 3.1** 共 79 个操作、74 条路径、99 个 schema。操作 ID 唯一。相对三期及三份单项契约分别通过 check-openapi，操作、路径与 schema 内容逐项等于来源并集。X01 增加目录与查询，X02 增加上传与元数据，X03 复用部署、评测、晋级、回滚和 Run 接口。P02 导出和独立快照复跑均通过 JWT、租户隔离、并发、生命周期审计、停用与开发模式检查。
- **W03** 空库及 V22 → V23 → V24 通过。旧定义可执行，扫描件走 OCR、文本走解析，四客户端同键防重，双支一次汇合，重启不重复计费。非法图、隔离、批次预算回滚、输出无效、父子取消及超时均通过。
- **W04** 空库及 V22 → V23 → V24 通过。升级保留两条工具授权，未自动授予 Agent 权限。两库各 16 次并发同意仅恢复一次。验证多步追踪、白名单、步数、Token、费用、每库三次总超时、提案到期、拒绝、中止、批准后恢复前撤权及主体停用。
- **W02** V21 → V22 → V23 → V24 通过。旧定义和输入映射保留，无自动授权。40 次批准、8 次批准、8 次拒绝及两轮各 40 次混合决定均只产生一组决定审计。顺序评测、取消、超时、恢复前撤权、固定绑定失效、停用审批人与工具均通过，数据库和 API 无错误。
- **单测与静态检查** Maven 离线 package 覆盖 19 个测试类共 105 项，失败、错误与跳过均为零。Python unittest 全量发现 94 项全部通过。联合 JAR 回归前后摘要不变。git diff --check 通过。Gitleaks 8.30.1 dir 扫描和私钥头、Bearer JWT 模式检查均无发现，范围为 Git 跟踪及未忽略的现存文件、JAR 应用资源和本轮测试日志。

## 复演

> 上文及末尾限制记录来源候选。发布分支复演使用 beta.4、同级 release-v040-beta3 目录下已核验的 beta.3 成品和更新后的四期清单。发布验证见[工程进度](../progress.md)。

使用普通用户，在独立整合区根目录、干净的 target 下运行。环境为 JDK 25.0.2、PostgreSQL 16.15、Python 3.15.0 与 cryptography，依赖和 Maven Wrapper 已缓存。四个来源工作区需位于同级目录。P02 占用回环端口 18092 和 15492，其余夹具动态选择端口。重打包时核对本轮前后摘要，构建时间可能影响新包摘要。

```bash
set -eu
umask 077
export JAVA_HOME=$(/usr/libexec/java_home -v 25)
export PATH="$JAVA_HOME/bin:/opt/homebrew/opt/postgresql@16/bin:$PATH"
export NO_PROXY=127.0.0.1,localhost
export no_proxy="$NO_PROXY"
unset PLATFORM_UPDATE_OPENAPI
base=../phase3-full-integration
(cd "$base" && shasum -a 256 -c docs/phase3/full-integration.sha256)
for n in x03 x01 x02; do
  (cd "../phase4-$n" && shasum -a 256 -c "docs/phase4/$n/files.sha256")
done
shasum -a 256 -c docs/phase4/full-integration.sha256
mkdir -p target/full target/w02 target/w04 target/x01/v24/target
jar=target/ai-capability-platform-0.4.0-beta.4.jar
old=target/ai-capability-platform-0.4.0-beta.3.jar
cp "../release-v040-beta3/$old" target/x03-base.jar
echo '1fef43166dd936fe0fa0bfe23106f18ea5095fb34a59d9016ca0938857a8c2d8  target/x03-base.jar' | shasum -a 256 -c -
cp target/x03-base.jar "target/x01/v24/$old"
./mvnw -o -B -ntp -Dtest='VllmDeploymentTest,ProviderProtocolTest,K03RoutingTest,ModelCallExecutorTest,ModelGatewayTest,ModelPropertiesTest,ModelExecutorStructuredStreamingTest,StructuredJsonDeltaParserTest,TextCandidatesExecutorTest,BillingPropertiesTest,QueryPlannerTest,Workflow*Test,WorkerServiceTest,JsonSchemaServiceTest,PcmWaveTest,KnowledgeFileScannerTest,RunServiceLoggingTest' package
shasum -a 256 "$jar" >target/full/jar.sha256
api=docs/openapi/platform-v1.json
PLATFORM_UPDATE_OPENAPI=1 P02_OPENAPI_OUTPUT=target/full/api.json python3 -B dev/check-p02.py
unzip -jo "$jar" 'BOOT-INF/lib/jackson-annotations-*.jar' 'BOOT-INF/lib/jackson-core-3*.jar' 'BOOT-INF/lib/jackson-databind-3*.jar' -d target/full
cat >target/full/Format.java <<'JAVA'
import java.nio.file.*;
import tools.jackson.databind.ObjectMapper;
class Format {
    public static void main(String[] args) throws Exception {
        var mapper = new ObjectMapper();
        var tree = mapper.readTree(Files.readString(Path.of("target/full/api.json")));
        Files.writeString(Path.of("target/full/platform-v1.json"),
            mapper.writerWithDefaultPrettyPrinter().writeValueAsString(tree) + "\n");
    }
}
JAVA
java -cp 'target/full/*' target/full/Format.java
cmp target/full/platform-v1.json "$api"
python3 -B dev/check-p02.py
for d in "$base" ../phase4-x03 ../phase4-x01 ../phase4-x02; do
  test -s "$d/$api"
  python3 -B dev/check-openapi.py "$api" --baseline "$d/$api"
done
python3 -B - "$jar" <<'PY'
import json, re, sys, zipfile
from pathlib import Path
api = Path("docs/openapi/platform-v1.json")
current = json.loads(api.read_bytes())
assert current == json.loads(Path("target/full/api.json").read_bytes())
roots = [Path("../phase3-full-integration"), *(Path("../phase4-" + n) for n in ("x03", "x01", "x02"))]
docs = [json.loads((root / api).read_bytes()) for root in roots]
def operations(doc):
    return {(m, p): op for p, item in doc["paths"].items() for m, op in item.items()
            if m in {"get", "post", "put", "delete", "patch", "head", "options", "trace"}}
def schemas(doc):
    return doc["components"]["schemas"]
for select in (operations, lambda d: d["paths"], schemas):
    seen = {}
    for doc in docs:
        for k, value in select(doc).items():
            assert k not in seen or seen[k] == value, k
            seen[k] = value
    assert seen == select(current), [k for k in seen if seen[k] != select(current).get(k)]
    print(len(seen), "exact union")
assert len({v["operationId"] for v in operations(current).values()}) == 79
print(sorted(operations(current).keys() - operations(docs[0]).keys()))
folder = Path("src/main/resources/db/migration")
def sources(root):
    return {p.name: p.read_bytes() for p in (root / folder).glob("*.sql")}
def migrations(jar):
    with zipfile.ZipFile(jar) as z:
        names = [n for n in z.namelist() if n.startswith("BOOT-INF/classes/db/migration/") and not n.endswith("/")]
        assert len(names) == 24
        return {Path(n).name: z.read(n) for n in names}
expected = sources(roots[0])
assert sorted(int(re.match(r"V(\d+)__", p)[1]) for p in expected) == list(range(1, 25))
assert expected == sources(Path(".")) == migrations("target/x03-base.jar") == migrations(sys.argv[1])
print("V1-V24 SQL identical")
PY
python3 -B dev/x03.py
python3 -B dev/x03.py --upgrade
python3 -B dev/x01.py
python3 -B dev/x01.py --upgrade
python3 -B dev/x02.py
python3 -B dev/x02.py --upgrade-from target/x01/v24
python3 -B dev/w03.py
python3 -B dev/w03.py --upgrade
python3 -B dev/w04.py
python3 -B dev/w04.py --upgrade
python3 -B dev/w02.py --check --upgrade
python3 -B -m unittest discover -s dev -p 'test_*.py'
shasum -a 256 -c target/full/jar.sha256
git diff --check
python3 -B - "$jar" <<'PY'
import re, shutil, subprocess, tempfile, zipfile, sys
from pathlib import Path
tracked = subprocess.check_output(["git", "ls-files", "-co", "--exclude-standard", "-z"]).decode().split("\0")
files = {Path(p) for p in tracked if p and Path(p).is_file()}
private = re.compile(rb"-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----|Bearer eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+")
with tempfile.TemporaryDirectory(dir="target/full") as tmp:
    root = Path(tmp)
    for p in files:
        dest = root / "source" / p
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(p, dest)
    with zipfile.ZipFile(sys.argv[1]) as z:
        for name in z.namelist():
            if name.startswith("BOOT-INF/classes/") and not name.endswith(".class"):
                z.extract(name, root)
    for p in [*Path("target/full").glob("*.log"), *Path("target/w02").glob("*.log"), *Path("target/w04").glob("*.log")]:
        shutil.copyfile(p, root / (p.parent.name + "-" + p.name))
    hits = [str(p) for p in root.rglob("*") if p.is_file() and private.search(p.read_bytes())]
    assert not hits, hits
    print(len(files), "source files, JAR resources and logs checked")
    subprocess.run(["gitleaks", "dir", "--redact", "--no-banner", tmp], check=True)
PY
```

复演只将导出文件写到 target，`cmp` 会在签收快照有差异时中止。重新生成时先审阅差异，再用 `target/full/platform-v1.json` 更新签收文件和对应清单。本轮保存的命令输出位于本区 target/full 下，复演默认将输出打印到终端。

## 限制与清理

X03 使用回环协议模拟，X01 仅覆盖合成快照及限定问法与指标，X02 仅覆盖合成 PCM WAV 离线分段。未使用真实外网、密钥、账单、生产数据或外部模型。W 系列用同一联合 JAR 配合 Flyway target 构造历史库。未运行发布级全量 Maven 容器套件、画布浏览器冒烟、生产升级、降级、长稳或多节点故障演练。

本轮启动的 API、内嵌 Worker、签发器、模型桩及临时 PostgreSQL 均已退出，临时目录及身份已清理，P02 两个端口无监听，未操作既有其他夹具。
