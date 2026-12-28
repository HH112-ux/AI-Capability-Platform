"""Only local, synthetic, single-use F07. Run from the F07 root with python3 -B."""
from contextlib import ExitStack
from hashlib import sha256
from http.server import ThreadingHTTPServer
from importlib import import_module
from pathlib import Path
from threading import Thread
import json, os, socket, subprocess, sys, tempfile

HERE = Path(__file__).resolve().parent
BASE = HERE.parents[1]
OUT = BASE / "target/f07" / sys.argv[1]
assert __debug__ and sys.argv[1].isalnum()
OUT.mkdir(parents=True)
os.environ.update(JAVA_HOME=subprocess.check_output(["/usr/libexec/java_home","-v","25"],text=True).strip(),
                  NODE_PATH=str(BASE / "target/f07/node_modules"))
JAR = "target/ai-capability-platform-0.4.0-beta.4.jar"
def digest(paths):
    h = sha256()
    for path in paths:
        h.update(path.read_bytes())
    return h.hexdigest()

def save(name, value):
    (OUT/name).write_text(json.dumps(value, ensure_ascii=False, indent=2)+"\n")

def port():
    with socket.socket() as s:
        s.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1)
        s.bind(("127.0.0.1",0))
        return s.getsockname()[1]

def runserver(server):
    Thread(target=server.serve_forever,daemon=True).start()
    stack.callback(server.shutdown)

def node(name, *args):
    result=subprocess.run(["node",name,*args],capture_output=True,text=True,timeout=140)
    if result.returncode:
        print(result.stderr[-1100:],flush=True)
        raise RuntimeError(name)
    print(name.name,"ok",flush=True)
    return result.stdout

def demo(server, resources):
    runserver(server)
    dev=BASE/"dev"
    start=node(dev/"f01/smoke.cjs","18772",OUT/"start","--require-api")
    first=json.loads(start.strip().splitlines()[-1])
    from replay import Client
    client=Client(fixture.API_PORT)
    first["contractHash"]=client.request("/capabilities/text-generation/versions/1")["contractHash"]
    def ledger():
        return client.request("/admin/apps/product-a/billing/runs/"+first["runId"])
    first["ledger"]=ledger()
    assert [i["type"] for i in first["ledger"]["entries"]]==["RESERVATION","SETTLEMENT"]
    save("start.json",first)
    node(HERE/"orders.cjs",OUT)
    node(dev/"f01/f05-smoke.cjs",OUT/"knowledge")
    node(dev/"f06/smoke.cjs",OUT/"budget","--integrated")
    node(HERE/"dashboard.cjs",OUT)
    from streams import exercise
    resources["/streams"] = (exercise(mock,fixture.API_PORT,save),"text/html")
    node(HERE/"streams.cjs",OUT)
    assert ledger()==first["ledger"]
    if "--inspect" in sys.argv:
        input("127.0.0.1:18772 · Enter to close")

with ExitStack() as stack:
    root=Path(stack.enter_context(tempfile.TemporaryDirectory(dir="/tmp",prefix="f07-")))
    dev = BASE / "dev"
    sys.path[:0] = [str(dev/"a04"), str(dev)]
    save("sources.json", {JAR: digest([BASE/JAR])})
    import isolated, f06
    fixture=import_module("check-p02")
    fixture.API_PORT,fixture.DB_PORT=port(),port()
    mock=stack.enter_context(ThreadingHTTPServer(("127.0.0.1",0),isolated.Provider))
    mock.calls,mock.mode=[],"normal"
    runserver(mock)
    with socket.socket() as s:
        s.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1)
        s.bind(("127.0.0.1",18772))
    config={"platform":{"security":{"development-applications":{
        "product-a":{"scopes":[fixture.MANAGE,"platform.dashboard.read","platform.billing.read"]},
        "demo-orders":{"tenant-id":fixture.TENANT,"admin":False,"scopes":["platform.catalog.manage"]}}},
        "model":{"retry-attempts":0},"billing":{"model-rates":"@banner=1000000/1000000"},
        "routing":{"deployments":{"banner":{"provider":"ollama","url":f"http://127.0.0.1:{mock.server_port}",
                  "model":"mock-candidates","grants":[fixture.TENANT+"/product-a"]}}}}}
    with fixture.database(root) as (db,_):
        db.update(SPRING_APPLICATION_JSON=json.dumps(config),PLATFORM_KNOWLEDGE_SCAN_MODE="disabled",
                  PLATFORM_INGESTION_ENABLED="true",PLATFORM_RUNTIME_WORKER_ENABLED="true",
                  PLATFORM_WORKER_POLL_INTERVAL="PT2S")
        with fixture.app(root,db,"development"):
            f06.serve(fixture.API_PORT,18772,False,demo)
    logs={file.name:file.read_text() for file in root.glob("*.log")}
    assert {"api-development.log","postgres.log"}.issubset(logs) and all(logs.values())
    for data in logs.values():
        assert not any(s in data for s in ("SYNTHETIC_F07","为一笔订单","PO-2047","星河门店","Caused by:","候选文案内容","Java 后端实战",
                       db["SPRING_DATASOURCE_PASSWORD"],db["SPRING_FLYWAY_PASSWORD"],"Bearer "))
    save("logs.json",dict(scannedBytes={k:len(v.encode()) for k,v in logs.items()},matches=0))
    check=subprocess.check_output([sys.executable,"-B",BASE/"dev/check-p05.py"],cwd=BASE,text=True)
    assert check.startswith("PASS ")
    (OUT/"p05.txt").write_text(check)
    logchecks=json.loads(subprocess.check_output([sys.executable,"-B",HERE/"logchecks.py"],text=True))
    save("logchecks.json",logchecks)
    save("runner.json",{p.name:digest([p]) for p in sorted(HERE.glob("*")) if p.is_file()})
    print("F07 PASS",OUT.name)
