"""F07 local JWT fixture. Only local synthetic identities and an empty database."""
import argparse
from hashlib import sha256
from http.client import HTTPConnection, HTTPException
from http.server import ThreadingHTTPServer
from importlib import import_module
import json
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
import sys
from tempfile import TemporaryDirectory
from threading import Thread

HERE = Path(__file__).resolve().parent
BASE = HERE.parents[1]
HOST = "127.0.0.1"
APP = r"[a-z0-9][a-z0-9-]{0,127}"
PREFIX = "/api/v1/apps/"
JAR = "target/ai-capability-platform-0.4.0-beta.2.jar"
USER_SCOPES = "capabilities.read runs.create runs.read"
MANAGER_SCOPES = "platform.applications.manage platform.catalog.manage platform.billing.read"
ANCHOR = "product-a"


def port():
    with socket.socket() as s:
        s.bind((HOST, 0))
        return s.getsockname()[1]


def build_handler(upstream, labels):
    import f01
    import f06
    pages = f06.compose(f01, False)
    for path in ("/admin.js", "/usage.js", "/admin.css", "/app.css"):
        filename, mime = f01.FILES[path]
        pages[path] = ((f01.ASSETS/filename).read_text(), mime)
    css, mime = pages["/app.css"]
    pages["/app.css"] = (css + """
    .app .select {max-width:min(56vw, 35rem)}
    #application {width:auto;max-width:100%}
    .delegation {padding:0 0 12px;overflow-wrap:anywhere;color:#31595c;font-size:14px}
    """, mime)
    pages["/mode"] = ('{"replay":false,"admin":true}', "application/json")
    # Expose only the components used in this candidate.
    for path in ("/", "/billing", "/admin"):
        html, mime = pages[path]
        html = re.sub(r'<a [^>]*href="/(?:knowledge|dashboard)"[^>]*>[^<]*</a>', "", html)
        html = re.sub(r'<button data-page="(?:access|lab)">[^<]*</button>', "", html)
        html = re.sub(r'(<input name="id" [^>]*placeholder=")[^"]+', r'\1使用已获委托的应用 ID', html)
        pages[path] = html, mime
    del pages["/knowledge"], pages["/dashboard"]
    # Keep all selectors bound to the authenticated session. No URL-based identity switch.
    selectors = {"/":"application", "/admin":"identity", "/billing":"actor"}
    billing, mime = pages["/billing.js"]
    guard = "if (['product-b','demo-orders'].includes(hash.get('actor'))) $('actor').value = hash.get('actor')"
    assert billing.count(guard) == 1
    pages["/billing.js"] = (billing.replace(guard, """
if (hash.has('actor') && hash.get('actor') !== $('actor').value) {
  hash.delete('run')
  hash.delete('actor')
  history.replaceState(null, '', location.pathname)
}
"""), mime)
    uuid = f01.UUID
    target = rf"admin/apps/{APP}"
    version = f01.VERSION.lstrip("/")
    billing_path = rf"billing(?:\?from=\d{{4}}-\d{{2}}-\d{{2}}&to=\d{{4}}-\d{{2}}-\d{{2}}|/runs/{uuid})"
    paths = {
        "GET": rf"capabilities|{version}|runs\?limit=20|runs/{uuid}(?:/events)?|"
               rf"admin/applications(?:/{APP}/audit)?|admin/capabilities|"
               rf"{target}/(?:deployments|capabilities/(?:text-generation|structured-extraction)/bindings|{billing_path})",
        "PUT": rf"admin/applications/{APP}(?:/status)?",
        "POST": rf"admin/capabilities/releases|{target}/{version}/(?:activate|rollback)|{version}/runs",
        "DELETE": rf"runs/{uuid}"
    }

    class Handler(f01.Handler):
        def do_GET(self):
            host = f"{HOST}:{self.server.server_port}"
            origin = "http://"+host
            if self.headers.get("Host") != host or self.headers.get("Origin", origin) != origin:
                return self.respond(403, {})
            if self.path == "/favicon.ico":
                return self.respond(204, b"")
            auth = self.headers.get("Authorization", "")
            label = labels.get(sha256(auth.encode()).digest())
            if not label:
                return self.respond(401, {})
            if self.command == "GET" and self.path in pages:
                data, mime = pages[self.path]
                if self.path in selectors:
                    key = selectors[self.path]
                    data, count = re.subn(rf'(<select id="{key}"[^>]*)>.*?</select>',
                                          rf'\g<1> disabled><option>{label}</option></select>', data)
                    assert count == 1
                    data = data.replace("</header>", '<div class="wrap delegation">隔离 JWT · 当前委托 '+label+'</div></header>')
                return self.respond(200, data.encode(), mime)
            route = re.fullmatch(PREFIX+APP+"/(?:"+paths[self.command]+")", self.path)
            if not route:
                return self.respond(404, {})
            # Forward only the original bearer. Spring checks app_id, activity, scopes and Run ownership.
            headers = {"Authorization": auth}
            body = None
            stream = self.path.endswith("/events")
            if stream:
                cursor = self.headers.get("Last-Event-ID", "0")
                if not re.fullmatch(r"[0-9]{1,18}", cursor):
                    return self.respond(400, {})
                headers.update({"Last-Event-ID": cursor, "Accept":"text/event-stream"})
            if self.command != "GET" and self.headers.get("Origin") != origin:
                return self.respond(403, {})
            if self.command in ("POST", "PUT"):
                length = self.headers.get("Content-Length", "")
                if self.headers.get_content_type() != "application/json" or not re.fullmatch(r"[1-9]\d{0,5}", length) or int(length)>500000:
                    return self.respond(400, {})
                headers["Content-Type"] = "application/json"
                body = self.rfile.read(int(length))
                if self.path.endswith("/runs"):
                    key = self.headers.get("Idempotency-Key", "")
                    if not re.fullmatch(uuid, key) or len(body)>300000:
                        return self.respond(400, {})
                    headers["Idempotency-Key"] = key
                    try:
                        payload = json.loads(body)
                        value = payload["input"]
                        fields = "/structured-extraction/" in self.path
                        if (payload != {"input": value, "mode":"ASYNC"} or not isinstance(value["text"], str)
                                or set(value) != ({"text","fields"} if fields else {"text"})
                                or fields and (not isinstance(value["fields"], list) or not 1<=len(value["fields"])<=50)):
                            raise ValueError()
                        value["text"].encode()
                    except (ValueError, KeyError, TypeError, RecursionError):
                        return self.respond(422, {})
            conn = HTTPConnection(HOST, upstream, timeout=12)
            self.started_stream = False
            try:
                conn.request(self.command, self.path, body, headers)
                r = conn.getresponse()
                if stream and r.status == 200:
                    if r.headers.get_content_type() != "text/event-stream":
                        return self.respond(502, {})
                    self.started_stream = True
                    self.send_response(200)
                    self.send_header("Content-Type", "text/event-stream")
                    self.send_header("Cache-Control", "no-store")
                    self.end_headers()
                    while chunk := r.read1(8192):
                        self.wfile.write(chunk)
                    return
                data = r.read()
                location = r.getheader("Location")
                if r.status==202 and location and re.fullmatch(PREFIX+label+"/runs/"+uuid, location):
                    self.send_response(202)
                    self.send_header("Location", location)
                    self.send_header("Cache-Control","no-store")
                    self.send_header("Content-Type","application/json")
                    self.send_header("Content-Length",str(len(data)))
                    self.end_headers()
                    self.wfile.write(data)
                    return
                self.respond(r.status, data)
            except (OSError, HTTPException):
                if not self.started_stream:
                    self.respond(502, {})
            finally:
                conn.close()

        do_PUT = do_POST = do_DELETE = do_GET
    return Handler


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("run")
    parser.add_argument("--application", help="Isolated test delegate to provision independently of registration")
    parser.add_argument("--manual", action="store_true", help="Open separate signed Chrome windows for up to 4 minutes")
    args = parser.parse_args()
    if not __debug__ or not re.fullmatch("[a-zA-Z0-9_-]+",args.run):
        raise SystemExit("Use a new alphanumeric run label and enable assertions")
    app = args.application or "trial-"+secrets.token_hex(5)
    if not re.fullmatch(APP, app) or app in (ANCHOR,"product-b"):
        raise SystemExit("Use an unregistered synthetic ID")
    out = BASE/"target/f07"/args.run
    out.mkdir(parents=True)
    os.environ["JAVA_HOME"] = subprocess.check_output(["/usr/libexec/java_home","-v","25"],text=True).strip()
    os.environ["NODE_PATH"] = str(BASE/"target/f07/node_modules")
    with TemporaryDirectory(prefix="f07jwt-", dir="/tmp") as temp:
        root = Path(temp)
        sys.path.insert(0, str(BASE/"dev"))
        fixture = import_module("check-p02")
        fixture.API_PORT, fixture.DB_PORT = port(), port()
        with fixture.database(root) as (env,_), fixture.issuer() as (issuer,sign):
            env.update(PLATFORM_RUNTIME_WORKER_ENABLED="true", PLATFORM_WORKER_POLL_INTERVAL="PT0.2S")
            with fixture.app(root,env,"jwt",issuer):
                fixture.call(401,fixture.A)
                grants = {"manager":(ANCHOR, MANAGER_SCOPES), "caller":(app, USER_SCOPES),
                          "other":("product-b",USER_SCOPES), "peer":(app, USER_SCOPES)}
                identities = {key:{"app":aid,"token":sign(scope,aid,subject="synthetic-"+key)}
                              for key,(aid,scope) in grants.items()}
                labels = {sha256(("Bearer "+v["token"]).encode()).digest():v["app"] for v in identities.values()}
                with ThreadingHTTPServer((HOST,0),build_handler(fixture.API_PORT,labels)) as server:
                    Thread(target=server.serve_forever, daemon=True).start()
                    try:
                        print("F07 isolated JWT ·",app,flush=True)
                        payload = dict(origin=f"http://{HOST}:{server.server_port}",identities=identities,
                                       manual=args.manual,out=str(out))
                        subprocess.run(["node",HERE/"browser.cjs"],input=json.dumps(payload),text=True,check=True,timeout=270)
                    finally:
                        server.shutdown()
        logs = [f.read_text() for f in root.glob("*.log")]
        assert logs and all(logs)
        for log in logs:
            assert all(mark not in log for mark in ["Bearer ","SYNTHETIC_F07","Caused by:",env["SPRING_DATASOURCE_PASSWORD"],
                      env["SPRING_FLYWAY_PASSWORD"],*(r["token"] for r in identities.values())])
        proof = dict(jar=sha256((BASE/JAR).read_bytes()).hexdigest(),app=app,manual=args.manual,missingBearerAtApi=401,logsScanned=len(logs),matches=0,
                     files={f.name:sha256(f.read_bytes()).hexdigest() for f in HERE.iterdir() if f.is_file()})
        (out/"build.json").write_text(json.dumps(proof,indent=2)+"\n")
        print("Manual session ended" if args.manual else "F07 JWT PASS")


if __name__=="__main__":
    main()
