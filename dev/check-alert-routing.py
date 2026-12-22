"""Drive repository rules with synthetic counters in a disposable internal network."""
from pathlib import Path
import secrets
import subprocess
import tempfile
import time

PROM = "prom/prometheus:v2.55.1"
MANAGER = "prom/alertmanager:v0.27.0"
RULES = Path(__file__).resolve().parents[1] / "ops/prometheus/alerts.yml"
FIXTURE = """
import json
from http.server import BaseHTTPRequestHandler, HTTPServer
class Receiver(BaseHTTPRequestHandler):
    counter = 0
    def do_GET(self):
        Receiver.counter += 10
        data = f"hikaricp_connections_timeout_total {Receiver.counter}\\nknowledge_parser_rejected_total {Receiver.counter}\\n"
        self.send_response(200)
        self.send_header("Content-Type", "text/plain; version=0.0.4")
        self.end_headers()
        self.wfile.write(data.encode())
    def do_POST(self):
        message = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        for alert in message['alerts']:
            print(self.path, alert['labels']['alertname'], alert['status'], flush=True)
        self.send_response(200)
        self.end_headers()
    def log_message(self, *args):
        pass
HTTPServer(('0.0.0.0', 8000), Receiver).serve_forever()
"""
PROM_CONFIG = """
global:
  scrape_interval: 1s
  scrape_timeout: 1s
  evaluation_interval: 1s
rule_files: [/tmp/alerts.yml]
alerting:
  alertmanagers:
    - static_configs: [{targets: ['manager:9093']}]
scrape_configs:
  - job_name: ai-capability-platform-api
    static_configs: [{targets: ['fixture:8000']}]
"""
ROUTES = """
route:
  receiver: warning
  group_by: [alertname]
  group_wait: 1s
  group_interval: 3s
  repeat_interval: 1h
  routes:
    - matchers: ['severity="critical"']
      receiver: critical
receivers:
  - name: warning
    webhook_configs: [{url: 'http://fixture:8000/warning'}]
  - name: critical
    webhook_configs: [{url: 'http://fixture:8000/critical'}]
"""


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True).strip()


def check():
    network = "alert-check-" + secrets.token_hex(6)
    containers = []
    docker("network", "create", "--internal", network)
    try:
        with tempfile.TemporaryDirectory() as folder:
            for name, image, config, command in [
                ("fixture", "python:3.12-slim", None, ["python", "-c", FIXTURE]),
                ("manager", MANAGER, ROUTES, ["--config.file=/tmp/check.yml", "--cluster.listen-address="]),
                ("prom", PROM, PROM_CONFIG, ["--config.file=/tmp/check.yml"])]:
                container = docker("create", "--pull=never", "--network", network, "--network-alias", name,
                                   "--cap-drop=ALL", image, *command)
                containers.append(container)
                if config:
                    file = Path(folder) / "check.yml"
                    file.write_text(config)
                    file.chmod(0o644)
                    docker("cp", str(file), container + ":/tmp/check.yml")
                if name == "prom":
                    docker("cp", str(RULES), container + ":/tmp/alerts.yml")
                docker("start", container)
            print(docker("exec", containers[-1], "promtool", "check", "rules", "/tmp/alerts.yml"))
            expected = {"/critical AICapabilityPlatformDatabaseConnectionTimeouts firing",
                        "/warning AICapabilityPlatformParserRejections firing"}
            deadline = time.monotonic() + 55
            while time.monotonic() < deadline:
                events = set(docker("logs", containers[0]).splitlines())
                if events - expected:
                    raise RuntimeError("Unexpected notification route")
                if events == expected:
                    print("PASS", *sorted(events))
                    return
                time.sleep(1)
            raise RuntimeError("Missing route: " + str(expected - events))
    finally:
        if containers:
            docker("rm", "-fv", *containers)
        docker("network", "rm", network)


if __name__ == "__main__":
    check()
