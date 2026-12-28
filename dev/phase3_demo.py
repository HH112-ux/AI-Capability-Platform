"""Loopback synthetic model only. Workflow, JWT, ledger and decisions use the W02 API."""
import argparse
import fcntl
import json
import os
import re
import signal
import socket
import sys
import tempfile
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Thread

import w02

fixture = w02.fixture
out = w02.base / "target/phase3"
order = r"[A-Z][0-9]{5}"


def simulate(prompt):
    if re.fullmatch(order, prompt):
        return "draft", f"【模拟答复草稿 · 未发送】您好，已收到您关于订单 {prompt} 的咨询。请补充需要核对的问题，方便我们为您查询。"
    data = json.loads(prompt)
    match = re.fullmatch(r"orderId:\s*(" + order + ")", data["text"])
    if not match or [f["name"] for f in data["fields"]] != ["orderId"]:
        raise ValueError()
    return "extract", json.dumps({"fields": {"orderId": match[1]}, "validation": {"valid": True, "errors": []}})


def message_text(message):
    value = message["content"]
    if isinstance(value, list):
        value = "".join(part["text"] for part in value)
    if not isinstance(value, str):
        raise ValueError()
    return value


class Model(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_POST(self):
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if self.path != "/v1/chat/completions" or not 0 < size <= 65536:
                raise ValueError()
            body = json.loads(self.rfile.read(size))
            if body["model"] != "local-deterministic":
                raise ValueError()
            messages = [message_text(m) for m in body["messages"]]
            step, content = simulate(messages[-1])
        except (ValueError, KeyError, TypeError, IndexError):
            self.send_error(400, "Expected synthetic order")
            return
        self.server.calls.append(step)
        reply = dict(id="sim-" + str(uuid.uuid4()), model=body["model"], created=int(time.time()))
        message = dict(role="assistant", content=content)
        # Synthetic units are Unicode character counts, never a provider quote.
        units = sum(map(len, messages))
        usage = dict(prompt_tokens=units, completion_tokens=len(content), total_tokens=units + len(content))
        if body.get("stream"):
            frames = [dict(index=0, delta=message, finish_reason=None),
                      dict(index=0, delta={"content": ""}, finish_reason="stop")]
            data = "".join("data: " + json.dumps(dict(reply, object="chat.completion.chunk", choices=[f]))
                           + "\n\n" for f in frames)
            data += "data: " + json.dumps(dict(reply, object="chat.completion.chunk", choices=[], usage=usage))
            data += "\n\ndata: [DONE]\n\n"
            mime = "text/event-stream"
        else:
            choice = dict(index=0, message=message, finish_reason="stop")
            data = json.dumps(dict(reply, object="chat.completion", choices=[choice], usage=usage))
            mime = "application/json"
        self.send_response(200)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(data.encode())))
        self.end_headers()
        self.wfile.write(data.encode())


def check(calls):
    version = w02.call("/admin/workflows", w02.definition, status=201)["version"]
    for decision, status in [("APPROVED", "SUCCEEDED"), ("REJECTED", "FAILED")]:
        offset = len(calls)
        path, proposal, body = w02.start(version)
        assert calls[offset:] == ["extract"]
        body["decision"] = decision
        receipt = w02.call(proposal + "/decisions", body, "reviewer")
        run = w02.wait(path, status)
        assert w02.call(proposal + "/decisions", body, "reviewer") == receipt
        steps = ["extract", "draft"] if decision == "APPROVED" else ["extract"]
        children = w02.assert_counts(path, len(steps), decision)
        assert calls[offset:] == steps
        assert all(c["usage"]["costStatus"] == "UNKNOWN" for c in children)
        if status == "SUCCEEDED":
            assert "A12345" in run["output"]["text"] and "模拟答复草稿" in run["output"]["text"]
        else:
            assert run["errorCode"] == "APPROVAL_REJECTED"
        print(run["workflowRunId"], decision, status, calls[offset:], run.get("output"),
              [(c["runId"], c["usage"]["costStatus"]) for c in children], flush=True)


def serve(sign):
    identities = out / "identities.json"
    tmp = identities.with_suffix(".tmp")
    try:
        while True:
            tmp.write_text(json.dumps(w02.issue(sign)))
            tmp.replace(identities)
            print(f"模拟模型 · API http://127.0.0.1:{fixture.API_PORT} · {identities}", flush=True)
            time.sleep(120)
    finally:
        tmp.unlink(missing_ok=True)
        identities.unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true")
    parser.add_argument("--port", type=int, default=18383)
    args = parser.parse_args()
    if not __debug__ or args.port in (18081, 18082) or not 1024 <= args.port <= 65535:
        parser.error("Enable assertions and choose a dedicated port.")
    os.umask(0o077)
    out.mkdir(exist_ok=True)
    with (out / "demo.lock").open("a") as lock, ThreadingHTTPServer((fixture.HOST, 0), Model) as model:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        with socket.socket() as api, socket.socket() as db:
            api.bind((fixture.HOST, 0 if args.check else args.port))
            db.bind((fixture.HOST, 0))
            fixture.API_PORT, fixture.DB_PORT = api.getsockname()[1], db.getsockname()[1]
        model.calls = []
        Thread(target=model.serve_forever, daemon=True).start()
        print("本机模拟订单提取和答复草稿，用量按字符模拟，费用未知，无外发。", flush=True)
        try:
            with tempfile.TemporaryDirectory(prefix="p3-", dir="/tmp") as temp:
                w02.state = Path(temp)
                with fixture.database(w02.state) as (env, _), fixture.issuer() as (issuer, sign):
                    env.update(PLATFORM_MODEL_MODE="openai", PLATFORM_MODEL_API_KEY="local",
                               PLATFORM_MODEL_BASE_URL=f"http://127.0.0.1:{model.server_port}/v1",
                               PLATFORM_MODEL_NAME="local-deterministic", PLATFORM_MODEL_RETRY_ATTEMPTS="0",
                               PLATFORM_RUNTIME_WORKER_ENABLED="true", PLATFORM_WORKER_POLL_INTERVAL="PT0.2S",
                               PLATFORM_WORKFLOW_POLL_INTERVAL_MILLISECONDS="200")
                    with fixture.app(w02.state, env, "jwt", issuer):
                        w02.tokens.update(w02.issue(sign), admin=sign("tools.manage tools.read", subject="w02-admin"))
                        w02.seed()
                        if args.check:
                            check(model.calls)
                        else:
                            try:
                                serve(sign)
                            except KeyboardInterrupt:
                                pass
        finally:
            model.shutdown()


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    main()
