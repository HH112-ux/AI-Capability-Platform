"""F01–F05 loopback-only UI. Run python3 dev/f01.py [--api-port 18081]."""
import argparse
import json
import re
from http.client import HTTPConnection, HTTPException
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from f01_replay import Replay

ASSETS = Path(__file__).parent / "f01"
GRAPH_FILES = {"/admin/document-flow": ("graph.html", "text/html"),
               "/graph.js": ("graph.js", "text/javascript"),
               "/graph.css": ("graph.css", "text/css"),
               "/graph.json": ("graph.json", "application/json")}
WORKFLOW_FILES = {"/admin/workflows": ("workflow.html", "text/html"),
                  "/canvas.js": ("canvas.js", "text/javascript"),
                  "/workflow.js": ("workflow.js", "text/javascript"),
                  "/workflow.css": ("workflow.css", "text/css"),
                  "/workflow-fixture.js": ("workflow-fixture.js", "text/javascript")}
FILES = {"/knowledge": ("knowledge.html", "text/html"),
         "/knowledge.js": ("knowledge.js", "text/javascript"),
         "/knowledge.css": ("knowledge.css", "text/css"),
         "/admin": ("admin.html", "text/html"), "/admin.js": ("admin.js", "text/javascript"),
         "/usage.js": ("usage.js", "text/javascript"),
         "/admin.css": ("admin.css", "text/css"), "/": ("index.html", "text/html"), "/app.js": ("app.js", "text/javascript"),
         "/app.css": ("app.css", "text/css")}
VERSION = r"/capabilities/(?:text-generation|structured-extraction)/versions/[1-9][0-9]{0,8}"
UUID = r"[a-fA-F0-9]{8}-(?:[a-fA-F0-9]{4}-){3}[a-fA-F0-9]{12}"
ROOT = r"/api/v1/apps/(product-[ab]|demo-orders)"
READ = re.compile(ROOT + rf"(/capabilities|{VERSION}|/runs\?limit=20|/runs/{UUID})")
EVENTS = re.compile(ROOT + rf"(/runs/{UUID}/events)")
CANCEL = re.compile(ROOT + rf"(/runs/{UUID})")
CREATE = re.compile(ROOT + rf"({VERSION}/runs)")


APP_ID = r"[a-z0-9][a-z0-9-]{0,127}"
ADMIN = ROOT + r"/admin/"
APPS = "applications/" + APP_ID
SUBJECT = r"access/subjects/[a-zA-Z0-9_-][a-zA-Z0-9_.@-]{0,255}"
TARGET = "apps/" + APP_ID
CAP = r"/capabilities/(?:text-generation|structured-extraction)"
MANAGEMENT = {
    "GET": re.compile(ADMIN + rf"(?:applications|{APPS}/audit|{SUBJECT}|capabilities|"
                      rf"evaluations/runs/{UUID}(?:/results)?|{TARGET}(?:/deployments|{CAP}/bindings))"),
    "PUT": re.compile(ADMIN + rf"(?:{APPS}(?:/status)?|{SUBJECT})"),
    "POST": re.compile(ADMIN + rf"(?:capabilities/releases|{TARGET}{VERSION}/(?:activate|rollback)|"
                       rf"apps/\1{VERSION}/candidates|evaluations/(?:datasets|runs))"),
}


SPACE = r"[a-zA-Z0-9][a-zA-Z0-9_-]{0,127}"
KB = ROOT + "/knowledge/"
KADMIN = ADMIN + "knowledge/"
KNOWLEDGE = {
    "GET": re.compile(KB + rf"(?:spaces|{SPACE}/(?:documents|upload-tasks/{UUID}))"),
    "POST": re.compile(KB + rf"{SPACE}/(?:answers|search)|" + KADMIN +
                       rf"(?:spaces|{SPACE}/(?:documents\?restricted=(?:true|false)|indexes/[1-9][0-9]{{0,15}}/activate|"
                       rf"upload-tasks(?:/{UUID}/(?:cancel|retry))?))"),
    "PUT": re.compile(KADMIN + rf"{SPACE}/documents/{UUID}/acl"),
}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass  # No request paths, headers or content in access logs.

    def respond(self, status, data, mime="application/json", location=None):
        if not isinstance(data, bytes):
            data = json.dumps(data, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", mime + "; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Content-Security-Policy", "default-src 'self'; object-src 'none'; "
                         "frame-ancestors 'none'; base-uri 'none'; form-action 'self'")
        if location and re.fullmatch(ROOT + "/runs/" + UUID, location):
            self.send_header("Location", location)
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        host = f"127.0.0.1:{self.server.server_port}"
        if self.headers.get("Host") != host or self.headers.get("Origin", "http://" + host) != "http://" + host:
            return self.respond(403, {})
        k03 = getattr(self.server, "k03", None)
        if self.command == "GET" and self.path == "/admin/k03" and k03:
            from k03 import render_report
            try:
                report = render_report()
            except (OSError, ValueError, KeyError, IndexError, TypeError, AttributeError):
                return self.respond(503, {"error": "请先运行 dev/k03-replay.sh 生成有效的本机报告。"})
            return self.respond(200, report, "text/html")
        workflow = getattr(self.server, "workflow", None)
        if workflow == "api" and self.path.startswith("/w01/"):
            from w01_proxy import forward
            return forward(self, host)
        if workflow == "api" and self.command == "GET" and self.path in GRAPH_FILES:
            name, mime = GRAPH_FILES[self.path]
            return self.respond(200, (ASSETS / name).read_bytes(), mime)
        if workflow and self.command == "GET" and self.path in WORKFLOW_FILES:
            name, mime = WORKFLOW_FILES[self.path]
            return self.respond(200, (ASSETS / name).read_bytes(), mime)
        if self.command == "GET" and self.path in FILES:
            name, mime = FILES[self.path]
            return self.respond(200, (ASSETS / name).read_bytes(), mime)
        if self.command == "GET" and self.path == "/mode":
            mode = {"replay": self.server.api_port is None, "admin": self.server.admin}
            if workflow:
                mode["workflow"] = workflow
            if k03:
                mode["k03"] = True
            return self.respond(200, mode)

        admin = self.command in MANAGEMENT and MANAGEMENT[self.command].fullmatch(self.path)
        knowledge = self.command in KNOWLEDGE and KNOWLEDGE[self.command].fullmatch(self.path)
        admin = admin or knowledge
        if admin and not self.server.admin:
            return self.respond(403, {})
        if self.command == "PUT" and not admin:
            return self.respond(404, {})
        create = self.command == "POST" and not admin
        cancel = self.command == "DELETE"
        stream = self.command == "GET" and EVENTS.fullmatch(self.path)
        route = admin or stream or (CREATE if create else CANCEL if cancel else READ).fullmatch(self.path)
        if not route:
            return self.respond(404, {})
        headers, body = {}, None
        if cancel and self.headers.get("Origin") != "http://" + host:
            return self.respond(403, {})
        if stream:
            cursor = self.headers.get("Last-Event-ID", "0")
            if not re.fullmatch(r"[0-9]{1,18}", cursor):
                return self.respond(400, {})
            headers = {"Accept": "text/event-stream", "Last-Event-ID": cursor}
        if knowledge and self.path.endswith("/upload-tasks"):
            length = self.headers.get("Content-Length", "")
            key = self.headers.get("Idempotency-Key", "")
            if (self.headers.get("Origin") != "http://" + host
                    or self.headers.get_content_type() != "multipart/form-data"
                    or not re.fullmatch(r"[a-zA-Z0-9_-]{1,70}", self.headers.get_boundary() or "")
                    or not re.fullmatch(UUID, key) or not re.fullmatch(r"[0-9]{1,7}", length)
                    or int(length) > 1_060_000):
                return self.respond(400, {})
            headers = {"Content-Type": self.headers["Content-Type"], "Idempotency-Key": key}
            body = self.rfile.read(int(length))
        elif admin and self.command != "GET":
            length = self.headers.get("Content-Length", "")
            if (self.headers.get("Origin") != "http://" + host
                    or self.headers.get_content_type() != "application/json"
                    or not re.fullmatch(r"[0-9]{1,6}", length) or int(length) > 500_000):
                return self.respond(400, {})
            headers = {"Content-Type": "application/json"}
            body = self.rfile.read(int(length))
            if self.path.endswith("/evaluations/runs"):
                # A missing/null revision silently selects the active binding upstream.
                try:
                    payload = json.loads(body.decode())
                    revision = payload["bindingRevision"]
                    if type(revision) is not int or not 1 <= revision < 2**53:
                        return self.respond(422, {})
                    body = json.dumps(payload, allow_nan=False).encode()
                except (ValueError, TypeError, KeyError, RecursionError):
                    return self.respond(422, {})
        if create:
            key = self.headers.get("Idempotency-Key", "")
            length = self.headers.get("Content-Length", "")
            if (self.headers.get("Origin") != "http://" + host
                    or self.headers.get_content_type() != "application/json"
                    or not re.fullmatch(UUID, key) or not re.fullmatch(r"\d{1,6}", length)
                    or int(length) > 300_000):
                return self.respond(400, {})
            headers = {"Content-Type": "application/json", "Idempotency-Key": key}
            body = self.rfile.read(int(length))
            try:
                payload = json.loads(body.decode())
                text = payload["input"]["text"]
                expected = {"text": text}
                if "/structured-extraction/" in self.path:
                    fields = payload["input"]["fields"]
                    if not isinstance(fields, list) or not 1 <= len(fields) <= 50:
                        return self.respond(422, {})
                    expected["fields"] = fields
                if not isinstance(text, str) or payload != {"input": expected, "mode": "ASYNC"}:
                    return self.respond(422, {})
                text.encode()
            except (ValueError, TypeError, KeyError, RecursionError):
                return self.respond(422, {})

        if self.server.api_port is None:
            status, data = self.server.replay.request(*route.groups(), headers, body, cancel)
            return self.respond(status, data, location=data.get("location") if status == 202 else None)

        # Never forward browser credentials, upstream cookies, or follow redirects.
        api = HTTPConnection("127.0.0.1", self.server.api_port, timeout=10)
        try:
            api.request(self.command, self.path, body, headers)
            response = api.getresponse()
            if stream and response.status == 200:
                if response.headers.get_content_type() != "text/event-stream":
                    return self.respond(502, {})
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream")
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                try:
                    while chunk := response.read1(8192):
                        self.wfile.write(chunk)
                except (HTTPException, OSError):
                    pass  # A partial stream is resumed by the client with its last complete ID.
                return
            data = response.read()
            location = response.getheader("Location")
            status = response.status
        except (HTTPException, OSError):
            return self.respond(502, {"code": "LOCAL_API_UNAVAILABLE"})
        finally:
            api.close()
        self.respond(status, data, location=location)

    do_PUT = do_GET
    do_POST = do_GET
    do_DELETE = do_GET


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=18080)
    parser.add_argument("--api-port", type=int, help="Confirmed isolated P01 stub port on 127.0.0.1")
    parser.add_argument("--admin", action="store_true", help="Enable management on a confirmed isolated P03 fixture only")
    parser.add_argument("--k03", action="store_true", help="Show local synthetic routing replay only")
    parser.add_argument("--w01", action="store_true", help="Enable synthetic workflow editor")
    parser.add_argument("--w01-api-port", type=int, help="Isolated W02 loopback API port")
    parser.add_argument("--w01-identities", type=Path, help="Local W02 fixture identities.json")
    args = parser.parse_args()
    if (args.w01_api_port is None) != (args.w01_identities is None):
        parser.error("--w01-api-port and --w01-identities must be used together")
    if args.w01_api_port is not None:
        if (args.w01 or args.api_port is not None or args.w01_api_port == args.port
                or not 1 <= args.w01_api_port <= 65535 or not args.w01_identities.is_file()):
            parser.error("Use a separate W02 port and fixture identities file without --api-port or --w01")
    if args.k03 and args.api_port is not None:
        parser.error("--k03 requires offline replay without --api-port")
    if args.admin and not args.api_port:
        parser.error("--admin requires an isolated local API port")
    if args.api_port is not None and (args.api_port == args.port or not 1 <= args.api_port <= 65535):
        parser.error("Choose a separate valid local API port")
    with ThreadingHTTPServer(("127.0.0.1", args.port), Handler) as server:
        server.workflow = "api" if args.w01_api_port else "fixture" if args.w01 else None
        server.w01_port = args.w01_api_port
        server.w01_identities = args.w01_identities
        server.admin = args.admin
        server.api_port = args.api_port
        if args.api_port is None:
            server.replay = Replay()
            server.k03 = args.k03
        mode = "协议回放" if args.api_port is None else f"本机 API 端口 {args.api_port}"
        if server.workflow:
            mode += f" · W01 → W02 本机端口 {args.w01_api_port}" if args.w01_api_port else " · W01 浏览器模拟"
        print(f"F01–F05 · {mode} · http://127.0.0.1:{server.server_port}/", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass
