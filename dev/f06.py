"""F06 UI + disposable P06-F05 stub. No external upstream or database options."""
import argparse
from datetime import datetime, timezone
from functools import partial
import hashlib
from http.server import ThreadingHTTPServer
from importlib import import_module
import json
import os
from pathlib import Path
import re
import socket
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
JAR = "target/ai-capability-platform-0.4.0-beta.1.jar"
ASSETS = HERE / "f06"


def compose(f05, archive):
    # Compose in memory. Fail if the contracted F05 insertion points have moved.
    files = {}
    def inject(text, old, new):
        if text.count(old) != 1:
            raise ValueError("F05 页面插入点已变更，请重新核对")
        return text.replace(old, new)

    script = (f05.ASSETS / "app.js").read_text()
    script = inject(script, 'body.append(summary,', 'body.append(ledgerLink($("application").value, runId));\n  body.append(summary,')
    script = inject(script, 'if (ctx === context) errorAt("submitError", e);',
                    'if (ctx === context) { errorAt("submitError", e); '
                    'if (e.message.startsWith("HTTP 429 QUOTA_EXCEEDED")) '
                    'refreshQuota($("submitError"), $("application").value, ctx.contract.capabilityId); }')
    files["/app.js"] = ('import {ledgerLink,refreshQuota} from "/ledger.js";\n' + script, "text/javascript")
    for name in ("ledger.js", "billing.js", "f06.css", "dashboard.js", "charts.js", "dashboard.css"):
        folder = ASSETS if (ASSETS / name).exists() else HERE / "dashboard"
        files["/" + name] = ((folder / name).read_text(), "text/css" if name.endswith(".css") else "text/javascript")

    today = datetime.now(timezone.utc).date().isoformat()
    start, end = ("2026-12-25", "2026-12-26") if archive else (today, today)
    label = "隔离合成 · 历史只读" if archive else "隔离合成 · P06 本机 API"
    brand = '<div class="wrap line"><strong>AI 能力平台　管理后台</strong>'
    dash = (HERE / "dashboard/index.html").read_text().replace("<!--brand-->", brand)
    dash = inject(dash, '<form id="filters" autocomplete="off">',
                  '<form id="filters" autocomplete="off"><label>管理身份<span class="select">'
                  '<select id="actor"><option>product-a</option><option>product-b</option></select></span></label>')
    dash = dash.replace("合成样例 · 未联调", label).replace('value="2026-12-13"', 'value="' + start + '"')
    dash = dash.replace('value="2026-12-26"', 'value="' + end + '"')
    dash = dash.replace("独立合成样例覆盖 2026-12-01 至 12-26，与文本生成回放分开。", "数据来自本次隔离库。")
    billing = (ASSETS / "billing.html").read_text().replace("{{mode}}", label)
    billing = billing.replace("{{from}}", start).replace("{{to}}", end)
    pages = {url:(f05.ASSETS / f05.FILES[url][0]).read_text() for url in ("/", "/admin", "/knowledge")}
    pages.update({"/dashboard":dash, "/billing":billing})
    links = [("/", "任务"), ("/admin", "应用与能力"), ("/knowledge", "知识库"),
             ("/billing", "用量与预算"), ("/dashboard", "数据看板")]
    for path, html in pages.items():
        nav = '<div class="f06-nav wrap" role="navigation" aria-label="功能导航">'
        for url, title in links:
            current = ' aria-current="page"' if path == url else ''
            nav += f'<a href="{url}"{current}>{title}</a>'
        html = inject(html, "</header>", "</header>" + nav + "</div>")
        html = inject(html, "</head>", '<link rel="stylesheet" href="/f06.css"></head>')
        files[path] = (html, "text/html")
    return files


def serve(backend, port, archive, run_server=None):
    f05 = import_module("f01")
    resources = compose(f05, archive)
    dates = r"\?from=\d{4}-\d{2}-\d{2}&to=\d{4}-\d{2}-\d{2}"
    routes = (f05.ADMIN + rf"(?:dashboard{dates}(?:&targetApplicationId={f05.APP_ID})?"
              rf"|{f05.TARGET}/billing(?:{dates}|/runs/{f05.UUID}))")
    f05.MANAGEMENT["GET"] = re.compile(f05.MANAGEMENT["GET"].pattern + "|" + routes)

    class Handler(f05.Handler):
        def do_GET(self):
            if self.path == "/favicon.ico":
                return self.respond(204, b"")
            if self.path not in resources:
                return super().do_GET()
            host = f"127.0.0.1:{self.server.server_port}"
            origin = "http://" + host
            if self.headers.get("Host") != host or self.headers.get("Origin", origin) != origin:
                return self.respond(403, {})
            html, mime = resources[self.path]
            self.respond(200, html.encode(), mime)

        def write(self):
            if archive:
                return self.respond(403, {})
            return super().do_GET()

        do_PUT = do_POST = do_DELETE = write

    with ThreadingHTTPServer(("127.0.0.1", port), Handler) as server:
        server.api_port = backend
        server.admin = True
        digest = hashlib.sha256((HERE.parent / JAR).read_bytes()).hexdigest()
        print(f"F06 {digest[:12]} · http://127.0.0.1:{port}/billing", flush=True)
        if run_server:
            run_server(server, resources)
        else:
            server.serve_forever()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--archive", action="store_true", help="Read-only copy seeded with the P06 dashboard fixture")
    args = parser.parse_args()
    if sys.platform == "darwin":
        os.environ["JAVA_HOME"] = subprocess.check_output(["/usr/libexec/java_home", "-v", "25"], text=True).strip()
    with tempfile.TemporaryDirectory(prefix="f06-", dir="/tmp") as temp:
        root = Path(temp)
        dashboard = import_module("check-dashboard")
        fixture = dashboard.fixture
        port = 18684 if args.archive else 18682
        fixture.API_PORT = port + 1
        fixture.DB_PORT = 15986 if args.archive else 15985
        for number in (port, fixture.API_PORT, fixture.DB_PORT):
            with socket.socket() as guard:
                guard.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                guard.bind((fixture.HOST, number))
        scopes = ["platform.applications.manage", "platform.dashboard.read", "platform.billing.read"]
        config = {"platform":{"security":{"development-applications":{"product-a":{"scopes":scopes}}}}}
        with fixture.database(root) as (db, _):
            db.update(SPRING_APPLICATION_JSON=json.dumps(config), PLATFORM_KNOWLEDGE_SCAN_MODE="disabled",
                      PLATFORM_INGESTION_ENABLED=str(not args.archive).lower(),
                      PLATFORM_RUNTIME_WORKER_ENABLED=str(not args.archive).lower(),
                      PLATFORM_WORKER_POLL_INTERVAL="PT4S")
            with fixture.app(root, db, "development"):
                if args.archive:
                    dashboard.seed(partial(dashboard.p03.fixture_sql, root))
                    fixture.call(200, dashboard.DAY)
                serve(fixture.API_PORT, port, args.archive)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
