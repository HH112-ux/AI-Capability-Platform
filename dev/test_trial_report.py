import json
import unittest

from trial_report import summarize


class TrialReportTest(unittest.TestCase):
    def setUp(self):
        binding = dict(capabilityId="text-generation", bindingRevision=3, contractHash="test")
        self.evaluation = dict(binding, version=1, totalCases=2, status="SUCCEEDED")
        self.run = dict(binding, capabilityVersion=1, runId="first", status="FAILED",
                        errorCode="STREAM_INTERRUPTED", usage={"stoppedBy": "RUN_TIMEOUT"},
                        createdAt="2026-10-01T01:00:00+00:00",
                        completedAt="2026-10-01T01:00:02+00:00", output={"text": "sensitive"})
        self.usage = dict(providerRequestId="private-id", costMicrounits=40, providerAttempts=1,
                          costStatus="ESTIMATED", usageStatus="CONFIRMED", currency="USD",
                          calls=[dict(resource="@one", number=1, provider="openai", modelVersion="v1")])
        self.rows = [dict(caseId="a", ordinal=1, status="FAILED", usage=self.usage,
                          assessment=dict(formatStatus="VALID", qualityPassed=True, counts={"rules": 2}),
                          review=dict(verdict="REJECT", reason="sensitive", reviewer="reader")),
                     dict(caseId="b", ordinal=2, status="ERROR", usage={"costStatus": "UNKNOWN"},
                          assessment=dict(formatStatus="INVALID", failures=["OUTPUT_INVALID"]))]

    def test_distinct_denominators_redaction_and_actual_charge(self):
        report = summarize(self.evaluation, self.rows, [self.run], "synthetic", ("USD", {"private-id": 49}))
        self.assertEqual(2, report["recorded"])
        self.assertEqual(1, report["qualityScored"])
        self.assertEqual(1, report["qualityPassed"])
        self.assertEqual({"VALID": 1, "INVALID": 1}, report["formatCounts"])
        self.assertEqual({"OUTPUT_INVALID": 1, "REVIEW_REJECTED": 1}, report["failureCounts"])
        self.assertEqual("RUN_TIMEOUT", report["productRuns"][0]["stoppedBy"])
        self.assertEqual(2000, report["productRuns"][0]["durationMillis"])
        self.assertEqual("BILLED", report["cases"][0]["accounting"]["cost"])
        self.assertEqual(9, report["cases"][0]["accounting"]["varianceMicrounits"])
        self.assertEqual("UNKNOWN", report["cases"][1]["accounting"]["cost"])
        for key in ["sensitive", "private-id", "reader"]:
            self.assertNotIn(key, json.dumps(report))

    def test_ambiguous_billing_and_retries_remain_estimates(self):
        for change in [dict(currency="EUR"), dict(providerAttempts=2), dict(providerRequestId="")]:
            self.run["usage"] = dict(self.usage, **change)
            report = summarize(self.evaluation, self.rows, [self.run], "synthetic", ("USD", {"private-id": 40}))
            self.assertEqual("ESTIMATED", report["productRuns"][0]["accounting"]["cost"])
        self.run["usage"] = self.usage
        report = summarize(self.evaluation, self.rows, [self.run], "synthetic", ("USD", {"private-id": 40}))
        self.assertEqual(1, report["unmatchedBillEntries"])
        self.assertEqual("ESTIMATED", report["cases"][0]["accounting"]["cost"])

    def test_duplicate_or_mixed_runs_are_rejected(self):
        with self.assertRaises(ValueError):
            summarize(self.evaluation, self.rows, [self.run, self.run], "synthetic")
        self.run["bindingRevision"] = 2
        with self.assertRaises(ValueError):
            summarize(self.evaluation, self.rows, [self.run], "synthetic")

    def test_incomplete_evaluation_preserves_unknown_usage(self):
        self.evaluation.update(status="FAILED", errorCode="EXTERNAL_OUTCOME_UNKNOWN",
                               pendingUsage={"usage": {"costStatus": "UNKNOWN", "usageStatus": "UNKNOWN"}})
        report = summarize(self.evaluation, [], [], "synthetic")
        self.assertEqual(0, report["qualityScored"])
        self.assertEqual("UNKNOWN", report["pendingAccounting"]["cost"])
