"""Run after dev/k03-replay.sh with all scenarios. Exercise the real F01 entry point with OS-assigned loopback ports."""
import json
import re
import subprocess
import sys
import unittest
from contextlib import contextmanager
from http.client import HTTPConnection
from pathlib import Path

from k03 import REPORT

COMMAND = [sys.executable, str(Path(__file__).with_name("f01.py")), "--port", "0"]


@contextmanager
def server(*args):
    with subprocess.Popen([*COMMAND, *args], stdout=subprocess.PIPE, text=True) as process:
        try:
            url = process.stdout.readline().strip()
            port = int(re.search(r"127\.0\.0\.1:(\d+)/", url)[1])
            yield port
        finally:
            process.terminate()
            process.wait(timeout=5)


def request(port, path, method="GET", headers=None):
    client = HTTPConnection("127.0.0.1", port, timeout=5)
    try:
        client.request(method, path, headers=headers or {})
        response = client.getresponse()
        return response.status, response.read().decode()
    finally:
        client.close()


class RoutingReplay(unittest.TestCase):
    def test_off_by_default(self):
        with server() as port:
            self.assertEqual({"replay": True, "admin": False}, json.loads(request(port, "/mode")[1]))
            self.assertEqual(404, request(port, "/admin/k03")[0])

    def test_no_upstream(self):
        result = subprocess.run([*COMMAND, "--k03", "--api-port", "1"], capture_output=True, timeout=5)
        self.assertEqual(2, result.returncode)
        self.assertIn(b"--k03 requires offline replay", result.stderr)

    def test_read_only(self):
        with server("--k03") as port:
            self.assertEqual({"replay": True, "admin": False, "k03": True}, json.loads(request(port, "/mode")[1]))
            self.assertEqual(403, request(port, "/api/v1/apps/product-a/admin/applications")[0])
            for headers in ({"Origin": "https://example.invalid"}, {"Host": "example.invalid"}):
                self.assertEqual(403, request(port, "/admin/k03", headers=headers)[0])
            for method in ("POST", "PUT", "DELETE"):
                self.assertEqual(404, request(port, "/admin/k03", method)[0])

    def test_rendering(self):
        with server("--k03") as port:
            status, html = request(port, "/admin/k03")
        self.assertEqual(200, status)
        self.assertIn("K03 v2 · 本机命令", html)
        self.assertNotIn("0 微美元", html)
        self.assertNotRegex(html, r"127\.0\.0\.1|https?://|apiKey|providerRequestId|prompt|<script")
        traces = json.loads(REPORT.read_text(encoding="utf-8"))["traces"]
        cards = re.findall(r"<article.*?</article>", html, re.S)
        self.assertEqual(10, len(cards))
        by_id = {row["scenario"]: card for row, card in zip(traces, cards)}
        for row in traces:
            card = by_id[row["scenario"]]
            self.assertIn(f"{row['elapsedMicros']/1000:.3f} ms", card)
            self.assertIn(row["binding"], card)
            self.assertEqual(row["attempts"], row["hits"])
            self.assertIn(f"模拟端命中 {len(row['hits'])} 次", card)
            self.assertNotIn("观测与预设场景不符", card)
            if not row["attempts"]:
                self.assertIn("未调用", card)
        self.assertIn("12 微美元", by_id["PRIMARY"])
        self.assertIn("22 微美元", by_id["REVERSED"])
        for scenario in ("UNPRICED", "FALLBACK", "INTERRUPTED"):
            self.assertIn("<strong>未知</strong>", by_id[scenario])
        self.assertIn("@alpha · MODEL_HTTP_503 → @beta · 完成", by_id["FALLBACK"])
        self.assertIn("请求 1 次 · 可见 1 段", by_id["INTERRUPTED"])
        self.assertIn("STREAM_INTERRUPTED", by_id["INTERRUPTED"])


if __name__ == "__main__":
    unittest.main()
