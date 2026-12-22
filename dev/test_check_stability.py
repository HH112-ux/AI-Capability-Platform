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


if __name__ == "__main__":
    unittest.main()
