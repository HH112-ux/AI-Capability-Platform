"""Disposable loopback harness adapted from A03. No external server or database option."""
from contextlib import contextmanager, ExitStack
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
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

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
BUILD = ROOT / "target/a04"
JAR = ROOT / "target/ai-capability-platform-0.4.0-beta.3.jar"
CASES = json.loads((HERE / "cases.json").read_text())


class Provider(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.path != "/api/chat" or not request.get("stream") or not request.get("format"):
            self.send_error(400)
            return
        mode = self.server.mode
        self.server.calls.append(mode)
        case = "BANNER-m4-wrong-length" if mode == "invalid" else "BANNER-m4-control"
        output = json.dumps(CASES[case]["fixedResponse"], ensure_ascii=False)
        self.send_response(200)
        self.send_header("Content-Type", "application/x-ndjson")
        self.end_headers()

        def frame(part, done):
            data = dict(model="mock-candidates", message=dict(role="assistant", content=part), done=done)
            if done:
                data.update(done_reason="stop", prompt_eval_count=12, eval_count=24)
            self.wfile.write((json.dumps(data) + "\n").encode())

        try:
            for i in range(0, len(output), 6):
                frame(output[i:i + 6], False)
                if mode in ("cancel", "disconnect", "resume"):
                    time.sleep(0.12 if mode != "resume" else 0.04)
            if mode != "interrupt":
                frame("", True)
        except (BrokenPipeError, ConnectionResetError):
            pass


@contextmanager
def isolated():
    BUILD.mkdir(parents=True, exist_ok=True)
    if not JAR.is_file():
        raise FileNotFoundError("Package the application first")
    with ExitStack() as stack:
        mock = stack.enter_context(ThreadingHTTPServer(("127.0.0.1", 0), Provider))
        mock.calls = []
        mock.mode = "normal"
        Thread(target=mock.serve_forever, daemon=True).start()
        stack.callback(mock.shutdown)
        scratch = Path(stack.enter_context(tempfile.TemporaryDirectory(prefix="a04-")))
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
        command("pg_ctl", "-D", pg, "-l", scratch / "pg.log", "-o", f"-h 127.0.0.1 -k '' -p {port}", "-w", "start")
        stack.callback(command, "pg_ctl", "-D", pg, "-m", "fast", "-w", "stop")
        command("createdb", "ai_platform")
        env.update(POSTGRES_USER="postgres", POSTGRES_DB="ai_platform", PLATFORM_DATABASE_RUNTIME_PASSWORD=password,
                   PLATFORM_DATABASE_MIGRATOR_PASSWORD=password)
        command("sh", ROOT / "dev/init-database.sh")
        jdbc = "jdbc:postgresql://127.0.0.1:" + port + "/ai_platform"
        env.update(SPRING_DATASOURCE_URL=jdbc, SPRING_DATASOURCE_USERNAME="platform_runtime",
                   SPRING_DATASOURCE_PASSWORD=password, SPRING_FLYWAY_USER="platform_migrator",
                   SPRING_FLYWAY_PASSWORD=password, PLATFORM_RUNTIME_WORKER_ENABLED="true",
                   PLATFORM_WORKER_POLL_INTERVAL="PT0.05S", PLATFORM_MODEL_MODE="stub")
        log = BUILD / "server.log"
        stream = stack.enter_context(log.open("w"))
        java = Path(os.environ["JAVA_HOME"]) / "bin/java"
        args = [java, "-jar", JAR, "--server.address=127.0.0.1", "--server.port=0",
                "--platform.model.retry-attempts=0", "--platform.billing.model-rates=@banner=1000000/1000000",
                "--platform.routing.deployments.banner.provider=ollama",
                f"--platform.routing.deployments.banner.url=http://127.0.0.1:{mock.server_port}",
                "--platform.routing.deployments.banner.model=mock-candidates",
                "--platform.routing.deployments.banner.grants=local-development-tenant/product-a"]
        process = subprocess.Popen(args,
                                   cwd=scratch, env=env, stdout=stream, stderr=subprocess.STDOUT)
        def stop():
            process.terminate()
            try:
                process.wait(timeout=20)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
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
        def outbox():
            query = """select json_agg(json_build_object('id', aggregate_id, 'event', event_type,
                         'payload', payload)) from platform_outbox
                       where event_type in ('run.delta','run.completed','run.failed','run.cancelled')"""
            return json.loads(subprocess.check_output(
                ["psql", "-XAt", "-v", "ON_ERROR_STOP=1", "-c", query], env=env, cwd=scratch))

        yield int(match[1]), mock, outbox
