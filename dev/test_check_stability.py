"""Protocol checks for the disposable stability drill (no Docker required)."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("stability", Path(__file__).with_name("check-stability.py"))
drill = importlib.util.module_from_spec(spec)
spec.loader.exec_module(drill)


class StabilityTest(unittest.TestCase):
    def test_nearest_rank_and_error_denominator(self):
        samples = [(i, "") for i in range(1, 101)] + [(500, "http_500_expected_200")]
        result = drill.summarize(samples, 10)
        self.assertEqual(result["successLatencyMs"], dict(samples=100, max=100, p50=50, p95=95, p99=99))
        self.assertEqual(result["errorRate"], 0.009901)
        self.assertEqual(result["successPerSecond"], 10)
        self.assertEqual(drill.summarize([], 1)["errorRate"], None)

    def test_metric_names_and_scope_are_exact(self):
        payload = ('# HELP metric summary\nmetric_age{kind="run"} 3\nmetric{kind="workflow"} 9\n'
                   'metric{kind="run",state="QUEUED"} 7.0\n')
        self.assertEqual(drill.metric(payload, "metric", 'kind="run"', 'state="QUEUED"'), 7)
        with self.assertRaises(drill.Failure):
            drill.metric(payload, "metric", 'kind="evaluation"')
        with self.assertRaises(drill.Failure):
            drill.metric(payload, "missing")

    def test_docker_units(self):
        self.assertEqual(drill.memory_mib("0.5GiB / 2GiB"), 512)
        self.assertEqual(drill.memory_mib("1536KiB / 2MiB"), 1.5)
        with self.assertRaises(drill.Failure):
            drill.memory_mib("not available")

    def test_load_requires_every_path_both_workers_and_no_loss(self):
        data = {k: drill.summarize([(2, "")], 1) for k in
                ("catalog", "accept", "completion", "endToEnd", "upload", "search", "answer")}
        data.update(dispatchMs={"samples": 1}, workersCompletingRuns=2,
                    resources={"poolMax": {"max": 4}, "apiMemoryMiB": {"samples": 1}})
        drill.check_load(data)
        for changes in ({"workersCompletingRuns": 1}, {"dispatchMs": {"samples": 0}}, {"upload": {}},
                        {"answer": {"errorRate": .1}}):
            with self.assertRaises(drill.Failure):
                drill.check_load({**data, **changes})

    def test_compose_cannot_inherit_secrets_or_project(self):
        with tempfile.TemporaryDirectory() as tmp, patch.dict("os.environ", {
                "COMPOSE_PROJECT_NAME": "private", "PLATFORM_MODEL_API_KEY": "not-a-key",
                "POSTGRES_PASSWORD": "not-a-password", "SPRING_DATASOURCE_URL": "private"}):
            stack = drill.Stack("image:dev", Path(tmp) / "overlay.yaml")
            self.assertNotIn("PLATFORM_MODEL_API_KEY", stack.env)
            self.assertNotIn("SPRING_DATASOURCE_URL", stack.env)
            self.assertNotIn("COMPOSE_PROJECT_NAME", stack.env)
            self.assertNotIn("not-a-password", stack.env.values())
            self.assertIn("/dev/null", stack.compose_args)
            self.assertRegex(stack.project, r"^stability-[0-9a-f]{12}$")

    def test_timeout_without_retry_after_or_fallback_is_not_success(self):
        class Fixture:
            def submit(self, case):
                return case

            def finish(self, run):
                return {"usage": {"providerAttempts": 3, "failedProviderAttempts": 2,
                                  "model": drill.BACKUP, "fallbackUsed": True, "degraded": True,
                                  "estimated": True, "failureCodes": ["MODEL_HTTP_429", "MODEL_TIMEOUT"]}}

            def calls(self, _):
                return [(0, "primary"), (0.1, "primary"), (10, "backup")]

        with self.assertRaisesRegex(drill.Failure, "backoff"):
            drill.model_fault(Fixture())

    def test_only_aggregate_report_and_unverified_slo_boundaries(self):
        result = {"result": "PASS", "seconds": 5, "clients": 3,
                  "slo": drill.slo({"accept": {"successLatencyMs": {"p95": 181}},
                                    "dispatchMs": {"p95": 95}}, {"expiryToSecondStartMs": 70})}
        with tempfile.TemporaryDirectory() as tmp:
            drill.write_reports(Path(tmp), result)
            report = json.loads((Path(tmp) / "stability.json").read_text())
            self.assertFalse(report["slo"]["accept"]["atOrBelowReference"])
            self.assertFalse(report["slo"]["streaming"]["measured"])
            self.assertNotIn(drill.SAMPLE, (Path(tmp) / "stability.md").read_text())

    def test_stage_plan_is_bounded_and_defaults_to_single_stage(self):
        self.assertEqual([(4, 60)], drill.parse_stages(None, 4, 60))
        self.assertEqual([(1, 10), (2, 20), (4, 30)],
                         drill.parse_stages("1:10,2:20,4:30", 4, 60))
        for invalid in ("", "0:10", "17:10", "1:4",
                        "1:86400,2:86400,3:86400,4:86400,5:86400,6:86400,7:86400,8:86400",
                        "one:ten", "1:10,2:20,3:30,4:40,5:50,6:60,7:70,8:80,9:90,"
                        "10:100,11:110,12:120,13:130"):
            with self.assertRaises((ValueError, AssertionError)):
                result = drill.parse_stages(invalid, 4, 60)
                if result:
                    raise AssertionError(invalid)

    def test_prometheus_url_and_token_file_fail_closed(self):
        self.assertEqual("https://prom.example.com", drill.safe_prometheus_base(
            "https://prom.example.com/"))
        self.assertEqual("http://127.0.0.1:9090", drill.safe_prometheus_base(
            "http://127.0.0.1:9090"))
        for invalid in ("http://prom.example.com", "https://user:pass@prom.example.com",
                        "https://prom.example.com/api", "https://prom.example.com?token=x",
                        "https://prom.example.com#fragment"):
            with self.assertRaises(ValueError):
                drill.safe_prometheus_base(invalid)
        with tempfile.TemporaryDirectory() as folder:
            token = Path(folder) / "token"
            token.write_text("not-a-real-token\n", encoding="utf-8")
            token.chmod(0o600)
            self.assertEqual("not-a-real-token", drill.read_token_file(token))
            token.chmod(0o644)
            with self.assertRaises(ValueError):
                drill.read_token_file(token)

    def test_prometheus_query_parsing_and_snapshot_has_no_token(self):
        payload = {"status": "success", "data": {"resultType": "vector",
                                                 "result": [{"value": [1, "2.5"]}]}}
        self.assertEqual(2.5, drill.parse_prometheus_query(payload))
        self.assertIsNone(drill.parse_prometheus_query(
            {"status": "success", "data": {"resultType": "vector", "result": []}}))
        with self.assertRaises(ValueError):
            drill.parse_prometheus_query({"status": "error"})
        collector = drill.PrometheusCollector(
            "http://127.0.0.1:9090", "{{SECRET_zk9q0n7m}}", "ai-capability-platform-api", 15)
        collector._query = lambda query: 1.0
        collector.collect_once()
        summary = collector.summary()
        self.assertEqual(1, summary["samples"])
        self.assertEqual(len(collector.queries), len(summary["values"][0]["values"]))
        self.assertNotIn("{{SECRET_zk9q0n7m}}", json.dumps(summary))

    def test_migration_version_tracks_flyway_files(self):
        versions = sorted(int(path.name[1:].split("__", 1)[0])
                          for path in drill.ROOT.glob("src/main/resources/db/migration/V*__*.sql"))
        self.assertEqual(versions, list(range(1, len(versions) + 1)))
        self.assertEqual(str(versions[-1]), drill.latest_migration_version())
        self.assertGreaterEqual(versions[-1], 16)

    def test_recovery_times_are_normalized_without_input_content(self):
        result = {
            "parser": {"restartToSearchMs": 12.5},
            "pool": {"unlockObservedToSuccessMs": 2.0},
            "database": {"restartToReadMs": 100.0, "restartToRunMs": 130.0},
            "takeover": {"expiryToSecondStartMs": 20.0, "killToSuccessMs": 40.0},
        }
        recovery = drill.recovery_times(result)
        self.assertEqual(20.0, recovery["takeoverExpiryToStartMs"])
        self.assertEqual(6, len(recovery))


if __name__ == "__main__":
    unittest.main()
