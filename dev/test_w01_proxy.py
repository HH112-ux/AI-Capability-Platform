"""Loopback protocol checks, no platform server, real identities or external network."""
import json
import tempfile
import threading
import unittest
from contextlib import closing
from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from uuid import uuid4

import f01

HOST = "127.0.0.1"
ROOT = "/api/v1/apps/product-a"


class Upstream(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        self.server.calls.append((self.command, self.path, self.headers, body))
        self.send_response(self.server.code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Set-Cookie", "mock=1")
        self.send_header("Location", "/ignored")
        self.end_headers()
        self.wfile.write(json.dumps(self.server.payload).encode())

    do_DELETE = do_POST = do_GET


def serve(handler):
    server = ThreadingHTTPServer((HOST, 0), handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server


class WorkflowProxyTest(unittest.TestCase):
    def setUp(self):
        Path("target").mkdir(exist_ok=True)
        directory = tempfile.TemporaryDirectory(dir="target")
        self.addCleanup(directory.cleanup)
        self.upstream = serve(Upstream)
        self.ui = serve(f01.Handler)
        for server in (self.upstream, self.ui):
            self.addCleanup(server.server_close)
            self.addCleanup(server.shutdown)
        self.upstream.calls = []
        self.upstream.code = 200
        self.upstream.payload = {"ok": True}
        self.ui.workflow = "api"
        self.ui.w01_port = self.upstream.server_port
        self.ui.w01_identities = Path(directory.name) / "identities.json"
        self.rotate()

    def rotate(self):
        self.ids = {role: "mock." + uuid4().hex + ".invalid" for role in ("author", "reviewer", "outsider")}
        temp = self.ui.w01_identities.with_suffix(".new")
        temp.write_text(json.dumps(self.ids))
        temp.replace(self.ui.w01_identities)

    def request(self, path, status=200, method="GET", body=None, **extra):
        client = HTTPConnection(HOST, self.ui.server_port, timeout=3)
        headers = {"Origin": f"http://{HOST}:{self.ui.server_port}", "Cookie": "client=1",
                   "Authorization": "untrusted", "Content-Type": "application/json", **extra}
        client.request(method, "/w01" + path, body, headers)
        response = client.getresponse()
        data = response.read()
        client.close()
        self.assertEqual(response.status, status)
        self.assertIsNone(response.getheader("Set-Cookie"))
        self.assertIsNone(response.getheader("Location"))
        self.assertTrue(all(v.encode() not in data for v in self.ids.values()))
        if status == 200:
            verb, route, received, payload = self.upstream.calls[-1]
            role = "reviewer" if path.startswith("/tools/") else "author"
            self.assertTrue(received.get("Authorization") == "Bearer " + self.ids[role])
            self.assertIsNone(received.get("Cookie"))
            self.assertEqual((verb, route, payload), (method, ROOT+path, body or b""))
            self.assertEqual(received.get("Idempotency-Key"), extra.get("Idempotency-Key"))
        else:
            self.assertEqual(data, b"{}")

    def test_rotation_and_unreadable_identity(self):
        for _ in range(2):
            self.request("/capabilities")
            self.request("/tools/proposals/" + str(uuid4()))
            self.rotate()
        file = self.ui.w01_identities
        file.unlink()
        self.request("/workflows", 502)
        file.write_text("{")
        self.request("/workflows", 502)
        file.write_text("{}")
        self.request("/workflows", 502)
        self.assertEqual(len(self.upstream.calls), 4)
        self.rotate()
        self.request("/workflows")

    def test_opt_in(self):
        self.ui.api_port = None
        self.ui.admin = False
        for mode in (None, "fixture", "api"):
            self.ui.workflow = mode
            for path in ("/mode", "/admin/workflows", "/workflow.js"):
                with closing(HTTPConnection(HOST, self.ui.server_port, timeout=3)) as client:
                    client.request("GET", path)
                    response = client.getresponse()
                    payload = response.read()
                    if path == "/mode":
                        self.assertEqual(json.loads(payload).get("workflow"), mode)
                    else:
                        self.assertEqual(response.status, 200 if mode else 404)
            if mode != "api":
                self.request("/capabilities", 404)
        self.assertFalse(self.upstream.calls)

    def test_routes(self):
        version = "/workflows/order-draft/versions/1"
        run = "/workflows/runs/" + str(uuid4())
        self.request("/admin/workflows", method="POST", body=b"{}")
        graph = "/workflows/document-flow/versions/1"
        self.request(graph)
        self.request(graph+"/runs", method="POST", body=b"{}", **{"Idempotency-Key":str(uuid4())})
        self.request("/workflows/unknown/versions/1", 404)
        self.request(version)
        self.request(version+"/runs", method="POST", body=b"{}", **{"Idempotency-Key":str(uuid4())})
        for suffix in ("", "/audit", "/children"):
            self.request(run + suffix)
        self.request("/tools/proposals/" + str(uuid4()) + "/decisions", method="POST", body=b"{}")
        self.request(run, method="DELETE")

    def test_fail_closed(self):
        self.request("/tools/proposals", 404)
        self.request("/workflows?role=reviewer", 404)
        self.request("/admin/workflows", 403, "POST", b"{}", Origin="http://localhost")
        self.request("/workflows/order-draft/versions/1/runs", 400, "POST", b"{}")
        self.assertFalse(self.upstream.calls)
        self.upstream.payload = self.ids
        self.request("/workflows", 502)
        for status in (302, 403, 409, 422):
            self.upstream.code = status
            self.request("/workflows", 502 if status == 302 else status)
        self.ui.workflow = None
        self.request("/workflows", 404)


if __name__ == "__main__":
    unittest.main()
