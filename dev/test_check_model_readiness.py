#!/usr/bin/env python3
"""Unit and end-to-end contract tests for dev/check-model-readiness.py."""

from __future__ import annotations

import contextlib
import importlib.util
import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "dev" / "check-model-readiness.py"
SMOKE_CORPUS = ROOT / "dev" / "fixtures" / "model-readiness-smoke.json"
SECRET = "fixture-bearer-sentinel-not-a-real-secret"
SOURCE_TEXT = "订单金额 125 元，客户 Alex"
QUESTION = "退款期限是多少天？"
QUERY = "退款期限"
QUOTE = "退款期限为 7 天。"


def load_module():
    spec = importlib.util.spec_from_file_location("check_model_readiness", SCRIPT)
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    spec.loader.exec_module(module)
    return module


class FakePlatform:
    def __init__(self):
        self.authorization: str | None = None
        self.run_usage = {
            "model": "fallback-model", "requestedModel": "primary-model",
            "inputTokens": 100, "outputTokens": 20, "costMicrounits": 42,
            "currency": "USD", "pricingConfigured": True, "estimated": False,
            "providerRequestId": "provider-123", "providerAttempts": 1,
            "failedProviderAttempts": 0, "fallbackUsed": False, "degraded": False,
            "failureCodes": [],
        }

    def request(self, base_url, path, token, *, method="GET", body=None, timeout=60, extra_headers=None):
        if token:
            self.authorization = "Bearer " + token
        if path == "/api/v1/health":
            return 200, {"status": "UP", "service": "ai-capability-platform"}
        if method == "GET" and path == "/api/v1/apps/product-a/runs/run-1":
            amount_start = SOURCE_TEXT.index("125")
            customer_start = SOURCE_TEXT.index("Alex")
            return 200, {
                "runId": "run-1", "status": "SUCCEEDED", "outcome": "COMPLETE",
                "output": {"fields": {"amount": 125, "customer": "Alex"},
                           "validation": {"valid": True, "errors": []}},
                "validation": {"valid": True, "fieldEvidence": [
                    {"field": "amount", "status": "FOUND", "startOffset": amount_start,
                     "endOffset": amount_start + 3, "text": "125"},
                    {"field": "customer", "status": "FOUND", "startOffset": customer_start,
                     "endOffset": customer_start + 4, "text": "Alex"},
                ]},
                "usage": self.run_usage,
                "errorCode": None, "errorMessage": None,
            }
        if method == "POST" and path.endswith("/retrieval-comparisons"):
            result = {
                "metrics": {
                    "indexRevision": 3, "topK": 5, "recallAtK": 1.0, "mrrAtK": 1.0,
                    "hitRateAtK": 1.0, "emptyResultRate": 0.0,
                    "results": [{"retrievedChunks": 1, "expectedSources": 1, "matchedSources": 1,
                                 "firstRelevantRank": 1, "recallAtK": 1.0, "reciprocalRank": 1.0}],
                },
                "p95Millis": 10.0, "sampleLatenciesMillis": [10.0],
            }
            return 200, {"embeddingModelId": "embedding-model", "lexical": result, "hybrid": result}
        if method == "POST" and path.endswith("/answers"):
            return 200, {
                "outcome": "COMPLETE", "answer": "[1] " + QUOTE,
                "citations": [{
                    "number": 1, "chunkId": "00000000-0000-0000-0000-000000000001",
                    "documentId": "00000000-0000-0000-0000-000000000002",
                    "sourceKey": "refund-policy", "title": "Refund",
                    "documentRevision": 1, "indexRevision": 3,
                    "startOffset": 0, "endOffset": len(QUOTE.encode("utf-16-le")) // 2,
                    "quote": QUOTE,
                }],
            }
        if method == "POST" and path.endswith("/runs"):
            return 202, {"runId": "run-1", "status": "QUEUED"}
        raise self.module.ApiCallError(404, "NOT_FOUND", method, path)


class ModelReadinessScriptTest(unittest.TestCase):
    module = load_module()

    def setUp(self):
        self.platform = FakePlatform()
        self.platform.module = self.module
        self.patcher = mock.patch.object(self.module, "api_request", new=self.platform.request)
        self.patcher.start()
        self.source_patcher = mock.patch.object(
            self.module, "source_metadata", return_value={"commit": "a" * 40, "dirty": False})
        self.source_patcher.start()
        self.base_url = "http://127.0.0.1:1"

    def tearDown(self):
        self.source_patcher.stop()
        self.patcher.stop()

    def run_script(self, corpus: dict, billing: dict | None = None, extra: list[str] | None = None):
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder)
            corpus_path = work / "corpus.json"
            corpus_path.write_text(json.dumps(corpus, ensure_ascii=False), encoding="utf-8")
            token_path = work / "token"
            token_path.write_text(SECRET + "\n", encoding="utf-8")
            token_path.chmod(0o600)
            output = work / "reports"
            argv = [
                "--base-url", self.base_url, "--application", "product-a", "--space", "faq",
                "--corpus", str(corpus_path), "--output-dir", str(output),
                "--token-file", str(token_path), "--environment-label", "ci-fixture",
                "--provider", "deepseek", "--model-label", "fixture-model", "--embedding-label", "fixture-embedding",
            ]
            if billing is not None:
                billing_path = work / "billing.json"
                billing_path.write_text(json.dumps(billing), encoding="utf-8")
                argv += ["--provider-billing", str(billing_path)]
            if extra:
                argv += extra
            stdout = io.StringIO()
            stderr = io.StringIO()
            with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
                code = self.module.main(argv)
            report_json = (output / "model-readiness.json").read_text(encoding="utf-8")
            report_markdown = (output / "model-readiness.md").read_text(encoding="utf-8")
            return code, json.loads(report_json), report_json, report_markdown, stdout.getvalue(), stderr.getvalue()

    def corpus(self, classification="smoke", provenance=True):
        payload = json.loads(SMOKE_CORPUS.read_text(encoding="utf-8"))
        payload["classification"] = classification
        if provenance:
            payload["provenance"] = {"source": "synthetic fixture", "owner": "test"}
        payload["thresholds"] = [
            {"metric": "retrieval.hybrid.recallAtK", "gte": 1.0},
            {"metric": "answers.successRate", "eq": 1.0},
            {"metric": "capabilities.evidenceCompleteness", "gte": 1.0},
        ]
        return payload

    def test_rejects_offsetting_invoice_errors(self):
        accounting = dict(providerRequests=[dict(providerRequestId=k, costMicrounits=10) for k in ("A", "B")],
                          currencies=["USD"], runsWithoutProviderRequestId=0, usageRuns=2, completedRuns=2,
                          pricedRuns=2, estimatedRuns=0)
        with mock.patch.object(self.module, "load_provider_billing", return_value=("USD", {"A": 9, "B": 11})):
            result = self.module.reconcile_billing("fixture", accounting)
        self.assertEqual(2, result["amountMismatches"])
        self.assertFalse(result["reconciled"])

    def test_cloud_zero_without_id_cannot_claim_local_exemption(self):
        self.platform.run_usage.update(costMicrounits=0, providerRequestId="")
        code, report, *_ = self.run_script(self.corpus("target"), {"currency": "USD", "entries": []},
                                          ["--require-target-gate"])
        self.assertEqual(2, code)
        self.assertFalse(report["billingReconciliation"]["reconciled"])

    def test_tokens_require_private_files_and_safe_origin(self):
        with tempfile.TemporaryDirectory() as folder:
            token = Path(folder) / "token"
            token.write_text(SECRET)
            token.chmod(0o644)
            with self.assertRaises(self.module.EvaluationError):
                self.module.read_token(str(token))
        for url in ["http://remote.invalid", "https://u@host", "https://host/?q=secret"]:
            with self.assertRaises(self.module.EvaluationError):
                self.module.checked_base(url)
        self.assertIsNone(self.module.NoRedirect().redirect_request(None))

    def test_smoke_report_computes_metrics_and_never_leaks_inputs_or_token(self):
        code, report, raw_json, markdown, stdout, stderr = self.run_script(
            self.corpus(), {"currency": "USD", "entries": [
                {"providerRequestId": "provider-123", "costMicrounits": 42}]})

        self.assertEqual(0, code)
        self.assertEqual("NOT_TARGET_ACCEPTANCE_EVIDENCE", report["evidenceStatus"])
        self.assertFalse(report["acceptanceEligible"])
        self.assertFalse(report["productionReleaseAuthorized"])
        self.assertEqual(1.0, report["retrieval"]["hybrid"]["recallAtK"])
        self.assertEqual(0.0, report["retrieval"]["deltaHybridMinusLexical"]["recallAtK"])
        self.assertEqual(1.0, report["answers"]["successRate"])
        self.assertEqual(1.0, report["answers"]["citationPrecision"])
        self.assertEqual(1.0, report["answers"]["quoteIntegrityRate"])
        self.assertEqual(1.0, report["capabilities"]["successRate"])
        self.assertEqual(1.0, report["capabilities"]["fieldAccuracy"])
        self.assertEqual(1.0, report["capabilities"]["evidenceCompleteness"])
        self.assertTrue(report["billingReconciliation"]["reconciled"])
        self.assertEqual("Bearer " + SECRET, self.platform.authorization)
        combined = raw_json + markdown + stdout + stderr
        for sensitive in (SECRET, QUESTION, QUERY, SOURCE_TEXT, QUOTE):
            self.assertNotIn(sensitive, combined)

    def test_target_gate_passes_only_with_provenance_thresholds_and_reconciled_billing(self):
        code, report, _, _, _, _ = self.run_script(
            self.corpus(classification="target"),
            {"currency": "usd", "entries": [
                {"providerRequestId": "provider-123", "currency": "USD", "costMicrounits": 42}]},
            ["--require-target-gate"])

        self.assertEqual(0, code)
        self.assertEqual("AUTOMATED_TARGET_GATE_PASSED", report["evidenceStatus"])
        self.assertTrue(report["acceptanceEligible"])
        self.assertEqual([], report["gateBlockers"])
        self.assertFalse(report["productionReleaseAuthorized"])
        self.assertEqual("REQUIRES_PRODUCTION_READINESS_REVIEW", report["reviewStatus"])

    def test_target_gate_fails_closed_without_provider_billing(self):
        code, report, _, _, _, _ = self.run_script(
            self.corpus(classification="target"), None, ["--require-target-gate"])

        self.assertEqual(2, code)
        self.assertEqual("AUTOMATED_TARGET_GATE_BLOCKED", report["evidenceStatus"])
        self.assertIn("provider_billing_not_reconciled", report["gateBlockers"])
        self.assertFalse(report["acceptanceEligible"])
        self.assertFalse(report["productionReleaseAuthorized"])

    def test_target_gate_blocks_dirty_source_tree(self):
        self.source_patcher.stop()
        self.source_patcher = mock.patch.object(
            self.module, "source_metadata", return_value={"commit": "a" * 40, "dirty": True})
        self.source_patcher.start()
        code, report, _, _, _, _ = self.run_script(
            self.corpus(classification="target"),
            {"currency": "USD", "entries": [
                {"providerRequestId": "provider-123", "costMicrounits": 42}]},
            ["--require-target-gate"])

        self.assertEqual(2, code)
        self.assertIn("source_tree_dirty_or_unknown", report["gateBlockers"])
        self.assertFalse(report["acceptanceEligible"])

    def test_local_zero_cost_without_provider_id_reconciles_with_empty_billing(self):
        self.platform.run_usage.update({
            "model": "qwen3.5:9b-mlx", "requestedModel": "qwen3.5:9b-mlx",
            "costMicrounits": 0, "pricingConfigured": True, "estimated": False,
            "providerRequestId": "",
        })
        code, report, _, _, _, _ = self.run_script(
            self.corpus(classification="target"),
            {"currency": "USD", "entries": []},
            ["--provider", "ollama", "--require-target-gate"])

        self.assertEqual(0, code)
        self.assertTrue(report["billingReconciliation"]["reconciled"])
        self.assertEqual(1, report["billingReconciliation"]["zeroCostWithoutProviderId"])
        self.assertEqual(0, report["billingReconciliation"]["missingProviderIdsUnreconciled"])

    def test_provider_billing_requires_an_explicit_currency(self):
        code, report, _, _, _, _ = self.run_script(
            self.corpus(classification="target"),
            {"entries": [{"providerRequestId": "provider-123", "costMicrounits": 42}]},
            ["--require-target-gate"])

        self.assertEqual(2, code)
        self.assertFalse(report["billingReconciliation"]["currencyConsistent"])
        self.assertIn("provider_billing_not_reconciled", report["gateBlockers"])

    def test_rejects_unstructured_provenance_and_invalid_citation_ids(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "corpus.json"
            payload = self.corpus(classification="target")
            payload["provenance"] = "unstructured"
            path.write_text(json.dumps(payload, ensure_ascii=False), encoding="utf-8")
            with self.assertRaises(self.module.EvaluationError):
                self.module.load_corpus(str(path))
        citation = {
            "number": 1, "chunkId": "not-a-uuid",
            "documentId": "00000000-0000-0000-0000-000000000002",
            "sourceKey": "refund-policy", "title": "Refund", "documentRevision": 1,
            "indexRevision": 3, "startOffset": 0,
            "endOffset": len(QUOTE.encode("utf-16-le")) // 2, "quote": QUOTE,
        }
        self.assertFalse(self.module.valid_citation(citation, 1)[0])

    def test_jsonl_corpus_and_deep_equality(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "corpus.jsonl"
            path.write_text("\n".join([
                json.dumps({"type": "metadata", "schemaVersion": 1, "name": "line-corpus",
                            "version": "1", "classification": "smoke"}),
                json.dumps({"type": "retrieval", "query": "query", "expectedSourceKeys": ["source"]}),
                json.dumps({"type": "capability", "capabilityId": "generate", "input": {"text": "x"}}),
            ]), encoding="utf-8")
            corpus, digest = self.module.load_corpus(str(path))
        self.assertEqual(1, len(corpus["retrieval"]))
        self.assertEqual(1, len(corpus["capabilities"]))
        self.assertEqual(64, len(digest))
        self.assertFalse(self.module.deep_equal(True, 1))
        self.assertTrue(self.module.deep_equal(1, 1.0))


class TargetContracts(unittest.TestCase):
    def test_probe_never_emits_token_or_response(self):
        from dev import check_target_access as access
        with mock.patch.object(access.api, "read_token", return_value=SECRET), \
             mock.patch.object(access.api, "api_request", return_value=(200, {"private": SECRET})):
            self.assertTrue(access.probe("https://app.invalid", "fixture", "valid", Path("."))["passed"])
            result = access.probe("https://app.invalid", "fixture", "revoked", Path("."))
            self.assertFalse(result["passed"])
            self.assertNotIn(SECRET, json.dumps(result))

    def test_pair_checks_scope_and_required_denominators(self):
        from dev.compare_model_reports import compare
        import copy
        cloud = dict(target=dict(provider="deepseek", application="app"),
                     corpus=dict(sha256="a"*64, sampleCounts=dict(answers=2, capabilities=2, retrieval=2)),
                     retrieval=dict(complete=True, topK=5, embeddingModels=["same"], indexRevisions=[1],
                                    hybrid=dict(recallAtK=1, mrrAtK=1)),
                     answers=dict(indexStable=True, indexRevisions=[1], citationPrecision=1, refusalAccuracy=1),
                     capabilities=dict(fieldAccuracy=1, evidenceCompleteness=1, p95Millis=9),
                     billingReconciliation=dict(reconciled=True, amountMismatches=0, ledgerCostMicrounits=9, currencies=["USD"]),
                     classification="target", evidenceStatus="AUTOMATED_TARGET_GATE_PASSED",
                     source=dict(commit="a"*40, dirty=False), gateBlockers=[])
        local = copy.deepcopy(cloud)
        local["target"]["provider"] = "ollama"
        self.assertFalse(compare(cloud, local)["productionReleaseAuthorized"])
        local["answers"]["refusalAccuracy"] = None
        with self.assertRaises(ValueError):
            compare(cloud, local)
        local["answers"]["refusalAccuracy"] = 1
        local["corpus"]["sha256"] = "b"*64
        with self.assertRaises(ValueError):
            compare(cloud, local)


if __name__ == "__main__":
    unittest.main()
