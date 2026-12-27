"""Synthetic replay only. Uses A03's disposable PostgreSQL pattern, no external endpoint option."""
from contextlib import ExitStack, closing
from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
import tempfile
from threading import Thread
import time
import uuid

ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / "target/ai-capability-platform-0.4.0-beta.2.jar"
APP = "/api/v1/apps/product-a"
SUBMIT = APP + "/capabilities/text-generation/versions/1/runs"
MARK = "SYNTHETIC_P05_" + secrets.token_hex(12)


def require(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def clean(data, label):
    require(MARK.encode() not in data, "Unexpected marker in " + label)


def request(port, path, body=None):
    with closing(HTTPConnection("127.0.0.1", port, timeout=15)) as conn:
        headers = {"Content-Type": "application/json", "Idempotency-Key": str(uuid.uuid4())}
        conn.request("GET" if body is None else "POST", path, body, headers)
        response = conn.getresponse()
        return response.status, response.read()


class Proxy(BaseHTTPRequestHandler):
    """Only allow the synthetic submit and the corresponding authorized read."""
    def log_message(self, *args):
        pass

    def do_POST(self):
        length = int(self.headers.get("Content-Length", "0"))
        if self.path != SUBMIT or not 0 < length <= 2048:
            self.send_error(400)
            return
        body = self.rfile.read(length)
        self.server.seen.append(MARK.encode() in body)
        status, result = request(self.server.upstream, SUBMIT, body)
        self.respond("submit", status, result)

    def do_GET(self):
        if self.path != self.server.read_path:
            self.send_error(404)
            return
        self.respond("read", *request(self.server.upstream, self.path))

    def respond(self, route, status, result):
        self.server.access.append({"route": route, "status": status})
        self.send_response(status)
        self.send_header("Content-Length", str(len(result)))
        self.end_headers()
        self.wfile.write(result)


def exercise(port, stack):
    proxy = stack.enter_context(HTTPServer(("127.0.0.1", 0), Proxy))
    proxy.upstream = port
    proxy.seen, proxy.access, proxy.read_path = [], [], None
    capture = []
    Thread(target=proxy.serve_forever, daemon=True).start()
    stack.callback(proxy.shutdown)

    def observe(path, body=b""):
        # Capture the serialized HTTP/1.0 exchange at our own socket, never a host interface.
        method = "POST" if body else "GET"
        wire = (f"{method} {path} HTTP/1.0\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\n"
                f"Content-Length: {len(body)}\r\n\r\n").encode() + body
        with socket.create_connection(("127.0.0.1", proxy.server_port), timeout=15) as sock:
            sock.sendall(wire)
            with sock.makefile("rb") as stream:
                response = stream.read(1_048_576)
        header, separator, data = response.partition(b"\r\n\r\n")
        require(separator and len(response) < 1_048_576, "invalid proxy exchange")
        require(MARK.encode() in (wire if body else response), "wire positive control missing")
        capture.append({"sentBytes": len(wire), "receivedBytes": len(response)})
        return int(header.split()[1]), data

    def submit(text):
        body = json.dumps({"input": {"text": text}, "mode": "ASYNC"}).encode()
        return observe(SUBMIT, body)

    status, receipt = submit(MARK)
    require(status == 202, f"submit status {status}")
    run_id = str(uuid.UUID(json.loads(receipt)["runId"]))
    for _ in range(100):
        status, result = request(port, APP + "/runs/" + run_id)
        require(status == 200, f"read status {status}")
        if json.loads(result)["status"] == "SUCCEEDED":
            break
        time.sleep(.1)
    require(MARK in json.loads(result)["output"]["text"], "missing authorized positive control")
    proxy.read_path = APP + "/runs/" + run_id
    status, read = observe(proxy.read_path)
    require(status == 200 and MARK in json.loads(read)["output"]["text"], "proxy read failed")
    # PostgreSQL jsonb rejects a NUL in a string. Verify the actual HTTP error boundary.
    status, error = submit(MARK + "\0")
    require(status == 500 and json.loads(error).get("code") == "DATABASE_ERROR", f"DB status {status}")
    clean(error, "HTTP problem")
    require(proxy.seen == [True, True], "proxy positive control")
    require(len(capture) == len(proxy.access) == 3, "empty capture")
    clean(json.dumps(proxy.access).encode(), "proxy access")
    clean(json.dumps(capture).encode(), "capture metadata")
    status, metrics = request(port, "/actuator/prometheus")
    require(status == 200 and b"platform_" in metrics, f"scrape status {status}")
    clean(metrics, "Prometheus")


def main():
    require(JAR.is_file(), "package the application first")
    with ExitStack() as stack:
        scratch = Path(stack.enter_context(tempfile.TemporaryDirectory(prefix="p05-")))
        pg = scratch / "db"
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = str(sock.getsockname()[1])
        password = secrets.token_urlsafe(32)
        env = dict(PATH=os.environ["PATH"], HOME=str(scratch), LC_ALL="C", PGUSER="postgres",
                   PGPORT=port, PGHOST="127.0.0.1", PGDATABASE="ai_platform", PGPASSWORD=password)
        def command(*argv, **kwargs):
            subprocess.run(argv, env=env, cwd=scratch, check=True, stdout=subprocess.DEVNULL, **kwargs)

        pwfile = scratch / "pw"
        pwfile.write_text(password + "\n")
        command("initdb", "-D", pg, "-U", "postgres", "--encoding=UTF8", "--auth=scram-sha-256", "--pwfile", pwfile)
        command("pg_ctl", "-D", pg, "-l", scratch / "pg.log", "-o", f"-h 127.0.0.1 -k '' -p {port} -c log_min_messages=fatal "
                "-c log_min_error_statement=panic -c log_parameter_max_length_on_error=0", "-w", "start")
        stack.callback(lambda: clean((scratch / "pg.log").read_bytes(), "PostgreSQL log"))
        stack.callback(command, "pg_ctl", "-D", pg, "-m", "fast", "-w", "stop")
        command("createdb", "ai_platform")
        env.update(POSTGRES_USER="postgres", POSTGRES_DB="ai_platform", PLATFORM_DATABASE_RUNTIME_PASSWORD=password,
                   PLATFORM_DATABASE_MIGRATOR_PASSWORD=password)
        command("sh", ROOT / "dev/init-database.sh")
        jdbc = "jdbc:postgresql://127.0.0.1:" + port + "/ai_platform"
        env.update(SPRING_DATASOURCE_URL=jdbc, SPRING_DATASOURCE_USERNAME="platform_runtime",
                   SPRING_DATASOURCE_PASSWORD=password, SPRING_FLYWAY_USER="platform_migrator",
                   SPRING_FLYWAY_PASSWORD=password, PLATFORM_RUNTIME_WORKER_ENABLED="true",
                   PLATFORM_MODEL_MODE="stub", PLATFORM_WORKER_POLL_INTERVAL="PT0.1S")
        log = scratch / "server.log"
        stream = stack.enter_context(log.open("w"))
        java = Path(os.environ["JAVA_HOME"]) / "bin/java"
        process = subprocess.Popen([java, "-jar", JAR, "--server.address=127.0.0.1", "--server.port=0"],
                                   cwd=scratch, env=env, stdout=stream, stderr=subprocess.STDOUT)
        def stop():
            process.terminate()
            try:
                process.wait(timeout=20)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
        stack.callback(lambda: clean(log.read_bytes(), "application stdout/stderr"))
        stack.callback(stop)
        for _ in range(300):
            match = re.search(r"Tomcat started on port (\d+)", log.read_text())
            if match:
                break
            if process.poll() is not None:
                raise RuntimeError(f"Server exited, see {log}")
            time.sleep(.2)
        else:
            raise RuntimeError(f"Server start timeout, see {log}")

        settings = subprocess.check_output(["psql", "-XAt", "-c",
            "show log_min_messages; show log_min_error_statement; show log_parameter_max_length_on_error;"],
            env=env, cwd=scratch)
        require(settings.splitlines() == [b"fatal", b"panic", b"0"], "unsafe PostgreSQL log settings")
        exercise(int(match[1]), stack)
        require(b"errorCode=DATABASE_ERROR" in log.read_bytes(), "missing database log category")
        require(not any(f.suffix.lower() in {".har", ".pcap", ".pcapng", ".saz", ".flow"}
                        for f in scratch.rglob("*")), "unexpected raw capture artifact")
        # Positive SQL control contains the marker on the client side, never print the raw error.
        sql = subprocess.run(["psql", "-XAt", "-v", "ON_ERROR_STOP=1"], cwd=scratch, env=env,
                             input=f"SELECT '{MARK}'::integer;".encode(), capture_output=True)
        require(sql.returncode != 0 and MARK.encode() in sql.stderr, "missing SQL positive control")
    print("PASS authorized Run echo, proxy x3, HTTP wire metadata x3, DB error, SQL control, Prometheus, app/PG logs")


if __name__ == "__main__":
    main()
