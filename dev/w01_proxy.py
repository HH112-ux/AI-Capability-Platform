"""Opt-in same-origin bridge for the isolated W02 synthetic fixture only."""
import json
import re
from http.client import HTTPConnection, HTTPException

ROOT = "/api/v1/apps/product-a"
UUID = r"[a-fA-F0-9]{8}-(?:[a-fA-F0-9]{4}-){3}[a-fA-F0-9]{12}"
VERSION = r"/workflows/(?:order-draft|document-flow)/versions/[1-9][0-9]{0,8}"
RUN = "/workflows/runs/" + UUID
PROPOSAL = "/tools/proposals/" + UUID
ROUTES = {
    "GET": re.compile(rf"/capabilities|/workflows|{VERSION}|{RUN}(?:/children|/audit)?|{PROPOSAL}"),
    "POST": re.compile(rf"/admin/workflows|{VERSION}/runs|{PROPOSAL}/decisions"),
    "DELETE": re.compile(RUN),
}


def forward(handler, host):
    """Use fixed upstream roles. Never forward request credentials, cookies or redirects."""
    path = handler.path.removeprefix("/w01")
    method = handler.command
    if method not in ROUTES or not ROUTES[method].fullmatch(path):
        return handler.respond(404, {})
    if method != "GET" and handler.headers.get("Origin") != "http://" + host:
        return handler.respond(403, {})
    body, headers = None, {}
    if method == "POST":
        length = handler.headers.get("Content-Length", "")
        if (handler.headers.get_content_type() != "application/json"
                or not re.fullmatch(r"[1-9][0-9]{0,4}", length) or int(length) > 16384):
            return handler.respond(400, {})
        headers["Content-Type"] = "application/json"
        if path.endswith("/runs"):
            key = handler.headers.get("Idempotency-Key", "")
            if not re.fullmatch(UUID, key):
                return handler.respond(400, {})
            headers["Idempotency-Key"] = key
        body = handler.rfile.read(int(length))
    role = "reviewer" if path.startswith("/tools/") else "author"
    api = HTTPConnection("127.0.0.1", handler.server.w01_port, timeout=10)
    try:
        identities = json.loads(handler.server.w01_identities.read_bytes())
        token = identities[role]
        if not isinstance(token, str) or not re.fullmatch(r"[\w-]+\.[\w-]+\.[\w-]+", token, re.ASCII):
            return handler.respond(503, {})
        headers["Authorization"] = "Bearer " + token
        api.request(method, ROOT + path, body, headers)
        response = api.getresponse()
        if not 200 <= response.status < 300:
            return handler.respond(response.status if response.status >= 400 else 502, {})
        data = response.read()
        if (response.headers.get_content_type() != "application/json"
                or any(isinstance(v, str) and v and v.encode() in data for v in identities.values())):
            return handler.respond(502, {})
        return handler.respond(response.status, json.loads(data))
    except (HTTPException, OSError, ValueError, KeyError, TypeError):
        return handler.respond(502, {})
    finally:
        api.close()
