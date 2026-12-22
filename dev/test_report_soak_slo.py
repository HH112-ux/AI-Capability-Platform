#!/usr/bin/env python3
"""Contract tests for the fail-closed SLO report generator."""
from __future__ import annotations

import contextlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "dev" / "report-soak-slo.py"
POLICY = ROOT / "dev" / "fixtures" / "soak-slo-policy.example.json"


def load_module():
    spec = importlib.util.spec_from_file_location("report_soak_slo", SCRIPT)
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    spec.loader.exec_module(module)
    return module


def report(classification="target_environment"):
    return {
        "schemaVersion": 2,
        "classification": classification,
        "result": "PASS",
        "revision": "a" * 40,
        "imageId": "sha256:" + "b" * 64,
        "environmentLabel": "target-staging-01",
        "configVersion": "config-2026-12-22",
        "startedAt": "2026-12-22T01:00:00Z",
        "finishedAt": "2026-12-22T02:00:00Z",
        "stages": [
            {"clients": 5, "seconds": 60, "load": {"accept": {"requests": 1000}}},
            {"clients": 10, "seconds": 60, "load": {"accept": {"requests": 2000}}},
            {"clients": 20, "seconds": 60, "load": {"accept": {"requests": 4000}}},
        ],
        "prometheusSnapshots": {
            "samples": 10,
            "values": [{"observedAt": "2026-12-22T01:01:00Z", "values": {}} for _ in range(10)],
        },
        "load": {
            "errorRate": 0.0005,
            "accept": {"requests": 7000, "successes": 6999,
                       "successLatencyMs": {"p95": 120}},
            "completion": {"successes": 6999, "successLatencyMs": {"p95": 900}},
            "dispatchMs": {"p95": 50},
            "upload": {"requests": 300, "successLatencyMs": {"p95": 700}},
            "search": {"requests": 300},
            "answer": {"requests": 300},
        },
        "recovery": {"takeoverExpiryToStartMs": 200},
    }


class SoakSloTest(unittest.TestCase):
    module = load_module()

    def setUp(self):
        self.policy = json.loads(POLICY.read_text(encoding="utf-8"))

    def test_local_measurement_cannot_pass_target_policy(self):
        result = self.module.evaluate(report("local_synthetic"), self.policy,
                                      "SRE Owner", "Security Reviewer")
        self.assertEqual("SLO_GATE_BLOCKED", result["status"])
        self.assertIn("classification_mismatch", result["blockers"])
        self.assertFalse(result["productionReleaseAuthorized"])

    def test_target_report_requires_owner_reviewer_and_clean_metadata(self):
        result = self.module.evaluate(report(), self.policy, None, None)
        self.assertEqual("SLO_GATE_BLOCKED", result["status"])
        self.assertIn("missing_owner_or_reviewer", result["blockers"])
        broken = report()
        broken["imageId"] = "sha256:short"
        broken["prometheusSnapshots"]["values"] = []
        result = self.module.evaluate(broken, self.policy, "SRE 张三", "安全复核")
        self.assertIn("invalid_image_digest", result["blockers"])
        self.assertIn("missing_or_incomplete_prometheus_snapshots", result["blockers"])

    def test_complete_target_evidence_passes_only_automated_gate(self):
        result = self.module.evaluate(report(), self.policy, "SRE 张三", "安全复核")
        self.assertEqual("AUTOMATED_TARGET_SLO_GATE_PASSED", result["status"])
        self.assertEqual([], result["blockers"])
        self.assertFalse(result["productionReleaseAuthorized"])
        self.assertTrue(all(row["passed"] for row in result["thresholds"]))
        self.assertTrue(all(row["passed"] for row in result["denominators"]))

    def test_threshold_and_denominator_fail_closed(self):
        broken = report()
        broken["load"]["accept"]["successLatencyMs"]["p95"] = 151
        broken["load"]["upload"]["requests"] = 9
        result = self.module.evaluate(broken, self.policy, "SRE", "Reviewer")
        self.assertEqual("SLO_GATE_BLOCKED", result["status"])
        self.assertIn("threshold_failed:load.accept.successLatencyMs.p95", result["blockers"])
        self.assertIn("denominator_failed:load.upload.requests", result["blockers"])

    def test_policy_paths_are_strict_and_local_policy_is_labeled(self):
        unsafe = dict(self.policy)
        unsafe["thresholds"] = {"__class__": {"operator": "eq", "value": 1}}
        with self.assertRaises(self.module.PolicyError):
            self.module.evaluate(report(), unsafe, "SRE", "Reviewer")
        local_policy = dict(self.policy, classification="local_synthetic",
                            allowLocalSynthetic=True, requirePrometheusSnapshots=False,
                            minimumStages=1, requiredMetadata=[], denominators=[])
        local = report("local_synthetic")
        local.pop("prometheusSnapshots")
        local["stages"] = local["stages"][:1]
        result = self.module.evaluate(local, local_policy)
        self.assertEqual("LOCAL_SLO_REFERENCE_PASSED", result["status"])

    def test_cli_writes_hashes_and_never_authorizes_release(self):
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder)
            source = work / "stability.json"
            source.write_text(json.dumps(report(), ensure_ascii=False), encoding="utf-8")
            output = work / "slo"
            stdout = io.StringIO()
            with contextlib.redirect_stdout(stdout):
                code = self.module.main([
                    "--report", str(source), "--policy", str(POLICY),
                    "--output-dir", str(output), "--owner", "SRE 张三", "--reviewer", "安全复核"])
            self.assertEqual(0, code)
            generated = json.loads((output / "slo-report.json").read_text(encoding="utf-8"))
            self.assertEqual(64, len(generated["reportSha256"]))
            self.assertEqual(64, len(generated["policySha256"]))
            self.assertFalse(generated["productionReleaseAuthorized"])
            self.assertNotIn("prompt", (output / "slo-report.md").read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
