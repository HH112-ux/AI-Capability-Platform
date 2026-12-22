#!/usr/bin/env python3
"""Contract tests for RC2 evidence aggregation, residual risk and signing policy checks."""
from __future__ import annotations

import contextlib
import copy
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "dev" / "check-rc2-release-gate.py"
FIXTURES = ROOT / "dev" / "fixtures"
EVAL = "2026-12-22T12:00:00Z"
REV = "a" * 40
IMG = "sha256:" + "b" * 64
JAR = "c" * 64
CFG = "config-2026-12-22"


def load_module():
    spec = importlib.util.spec_from_file_location("check_rc2_release_gate", SCRIPT)
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    spec.loader.exec_module(module)
    return module


def codes(blockers):
    return {item["code"] for item in blockers}


def binding():
    return {"revision": REV, "imageId": IMG, "jarSha256": JAR, "configVersion": CFG}


def candidate():
    return dict(binding(), cleanSource=True)


def risk_policy():
    return {
        "schemaVersion": 1,
        "classification": "target_production",
        "blockSeverities": ["CRITICAL", "HIGH"],
        "acceptedSeverities": ["MEDIUM", "LOW"],
        "requireWrittenAcceptance": True,
        "requireCompensatingControls": True,
        "maximumAcceptanceDays": 180,
        "maximumScanDatabaseAgeHours": 24,
        "maximumScanAgeHours": 72,
        "requiredApprovers": ["owner", "reviewer"],
    }


def signing_policy():
    return {
        "schemaVersion": 1,
        "classification": "target_production",
        "allowedRegistries": ["registry.example.internal/platform"],
        "allowedTransports": ["https"],
        "forbidLoopbackRegistry": True,
        "requireImmutableDigestReference": True,
        "requireHardwareBackedKey": True,
        "allowedKeyProviders": ["pkcs11-hsm", "cloud-kms-hsm"],
        "allowedAlgorithms": ["ECDSA_P256_SHA256", "RSA_PSS_SHA256", "ED25519"],
        "requireTransparency": True,
        "transparencyModes": ["rekor", "approved_offline"],
        "requireNegativeVerification": True,
        "requirePayloadDigestMatch": True,
        "maximumSignatureAgeHours": 168,
        "minimumApprovals": 2,
        "requiredRoles": ["security_owner", "release_owner"],
    }


def scan_report():
    return {
        "schemaVersion": 1,
        "classification": "target_production",
        "toolVersion": "0.76.2",
        "dbUpdatedAt": "2026-12-22T08:00:00Z",
        "scannedAt": "2026-12-22T10:00:00Z",
        "gate": "PASS",
        **binding(),
        "summary": {"critical": 0, "high": 0, "medium": 1, "low": 1, "unknown": 0},
        "findings": [
            {"id": "CVE-2026-1001", "package": "libfoo", "severity": "MEDIUM"},
            {"id": "CVE-2026-1002", "package": "libbar", "severity": "LOW"},
        ],
    }


def risk_acceptance():
    scope = IMG + " " + REV
    return {
        "schemaVersion": 1,
        "classification": "target_production",
        "candidate": binding(),
        "scanSha256": "0" * 64,
        "evaluatedAt": EVAL,
        "approvals": [
            {
                "id": "CVE-2026-1001", "package": "libfoo", "severity": "MEDIUM",
                "owner": "安全负责人", "reviewer": "平台负责人",
                "rationale": "Affected parser path is unreachable from untrusted input.",
                "compensatingControls": ["egress denied and file types restricted"],
                "approvalReference": "RA-2026-001",
                "acceptedAt": "2026-12-22T09:00:00Z", "expiresAt": "2027-03-22T09:00:00Z",
                "scope": scope,
            },
            {
                "id": "CVE-2026-1002", "package": "libbar", "severity": "LOW",
                "owner": "安全负责人", "reviewer": "平台负责人",
                "rationale": "Low impact information disclosure limited to container metadata.",
                "compensatingControls": ["read-only root filesystem"],
                "approvalReference": "RA-2026-002",
                "acceptedAt": "2026-12-22T09:05:00Z", "expiresAt": "2027-03-22T09:05:00Z",
                "scope": scope,
            },
        ],
    }


def signature_evidence():
    return {
        "schemaVersion": 1,
        "classification": "target_production",
        "candidate": binding(),
        "signatureReference": "registry.example.internal/platform@" + IMG,
        "registry": {"host": "registry.example.internal", "repository": "platform",
                     "transport": "https", "immutableDigest": True},
        "signedAt": "2026-12-22T10:30:00Z",
        "verifiedAt": "2026-12-22T11:00:00Z",
        "signer": {
            "provider": "pkcs11-hsm", "keyReference": "hsm://platform-signing/rc2",
            "keyId": "signing-key-2026-12", "hardwareBacked": True,
            "algorithm": "ECDSA_P256_SHA256",
        },
        "transparency": {
            "mode": "rekor", "logUrl": "https://rekor.example.internal",
            "entryUuid": "entry-uuid-0001", "includedAt": "2026-12-22T10:31:00Z",
        },
        "payload": {"mediaType": "application/vnd.oci.image.manifest.v1+json", "digest": IMG},
        "verification": {
            "positive": {
                "verifier": "cosign v3.1.7", "exitCode": 0, "verifiedDigest": IMG,
                "verifiedAt": "2026-12-22T11:00:00Z", "policyReference": "POLICY-RC2-001",
            },
            "negative": {
                "wrongKeyId": "wrong-signing-key", "exitCode": 1, "expectedFailure": True,
                "reason": "signature verification failed", "verifiedAt": "2026-12-22T11:01:00Z",
            },
        },
        "approvals": [
            {"name": "安全负责人", "role": "security_owner", "approvedAt": "2026-12-22T11:30:00Z"},
            {"name": "发布负责人", "role": "release_owner", "approvedAt": "2026-12-22T11:35:00Z"},
        ],
    }


def phase_report(phase):
    return {
        "schemaVersion": 1,
        "phase": phase,
        "classification": "target_environment",
        **binding(),
        "startedAt": "2026-12-22T08:00:00Z",
        "finishedAt": "2026-12-22T09:00:00Z",
        "owner": "阶段负责人-" + phase,
        "reviewer": "阶段复核人-" + phase,
        "conclusion": "GO",
        "productionReleaseAuthorized": False,
        "checks": [{"name": "target-evidence", "passed": True, "evidenceSha256": "d" * 64}],
        "risks": [],
    }


def base_docs():
    docs = {f"report-{phase}": phase_report(phase) for phase in (f"P{i}" for i in range(1, 9))}
    docs.update({
        "sbom": {"bomFormat": "CycloneDX", "components": [{"name": "component-one"}]},
        "licenses": {"checked": True, "components": [{"name": "component-one"}]},
        "scan": scan_report(),
        "risk_policy": risk_policy(),
        "risk_acceptance": risk_acceptance(),
        "signing_policy": signing_policy(),
        "signature": signature_evidence(),
    })
    return docs


def dump(document):
    return (json.dumps(document, ensure_ascii=False, indent=2, sort_keys=True) + "\n").encode("utf-8")


def sha(data):
    return hashlib.sha256(data).hexdigest()


def write_bundle(root: Path, prepare=None, mutate=None):
    docs = base_docs()
    docs["risk_acceptance"]["scanSha256"] = sha(dump(docs["scan"]))
    if prepare is not None:
        prepare(docs)
        docs["risk_acceptance"]["scanSha256"] = sha(dump(docs["scan"]))
    paths = {}
    for phase in (f"P{i}" for i in range(1, 9)):
        paths["report-" + phase] = Path("reports") / f"{phase}.json"
    paths.update({
        "sbom": Path("supply/sbom.json"), "licenses": Path("supply/licenses.json"),
        "scan": Path("supply/vulnerabilities.json"), "risk_policy": Path("supply/risk-policy.json"),
        "risk_acceptance": Path("supply/risk-acceptance.json"),
        "signing_policy": Path("supply/signing-policy.json"),
        "signature": Path("supply/signature.json"),
    })
    hashes = {}
    for name, relative in paths.items():
        target = root / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        data = dump(docs[name])
        target.write_bytes(data)
        hashes[name] = sha(data)
    bundle = {
        "schemaVersion": 1,
        "classification": "rc2_target_candidate",
        "candidate": candidate(),
        "evaluatedAt": EVAL,
        "reports": [
            {"phase": f"P{i}", "path": str(paths[f"report-P{i}"]), "sha256": hashes[f"report-P{i}"]}
            for i in range(1, 9)
        ],
        "supplyChain": {
            "sbom": {
                "path": str(paths["sbom"]), "sha256": hashes["sbom"],
                "generatedAt": "2026-12-22T10:00:00Z", **binding(),
                "components": 217, "unknownLicenses": 0, "reviewItems": 0,
            },
            "licenseInventory": {
                "path": str(paths["licenses"]), "sha256": hashes["licenses"],
                "generatedAt": "2026-12-22T10:00:00Z", **binding(),
                "checked": True, "reviewItems": 0,
            },
            "vulnerabilities": {"path": str(paths["scan"]), "sha256": hashes["scan"]},
            "riskPolicy": {"path": str(paths["risk_policy"]), "sha256": hashes["risk_policy"]},
            "riskAcceptance": {"path": str(paths["risk_acceptance"]),
                               "sha256": hashes["risk_acceptance"]},
            "signingPolicy": {"path": str(paths["signing_policy"]), "sha256": hashes["signing_policy"]},
            "signature": {"path": str(paths["signature"]), "sha256": hashes["signature"]},
        },
        "releaseAuthorization": {"granted": False, "reference": None, "authorizedBy": None,
                                 "authorizedAt": None},
    }
    if mutate is not None:
        mutate(bundle, docs, hashes)
    bundle_path = root / "rc2-bundle.json"
    bundle_path.write_bytes(dump(bundle))
    return bundle_path, bundle, docs


class Rc2GateTest(unittest.TestCase):
    module = load_module()

    def evaluate(self, prepare=None, mutate=None):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path, bundle, docs = write_bundle(root, prepare=prepare, mutate=mutate)
            if mutate is not None and getattr(self, "rewrite_after_mutate", False):
                pass
            return self.module.validate_bundle(root, bundle)

    def test_valid_bundle_passes_without_authorizing_release(self):
        report = self.evaluate()
        self.assertEqual("RC2_EVIDENCE_GATE_PASSED", report["status"], report["blockers"])
        self.assertFalse(report["productionReleaseAuthorized"])
        self.assertFalse(report["mergeOrTagPerformed"])
        self.assertEqual(8, report["phaseCount"])
        self.assertEqual("RESIDUAL_RISK_ACCEPTED", report["supplyChain"]["risk"]["status"])
        self.assertEqual("FORMAL_SIGNING_VERIFIED", report["supplyChain"]["signing"]["status"])
        self.assertEqual(217, report["supplyChain"]["sbom"]["components"])

    def test_example_bundle_fails_closed(self):
        bundle = json.loads((FIXTURES / "rc2-evidence-bundle.example.json").read_text(encoding="utf-8"))
        report = self.module.validate_bundle(FIXTURES, bundle)
        self.assertEqual("RC2_EVIDENCE_GATE_BLOCKED", report["status"])
        found = codes(report["blockers"])
        self.assertIn("bundle_not_rc2_target_candidate", found)
        self.assertIn("candidate_source_not_clean", found)

    def test_missing_and_duplicate_phases_rejected(self):
        def missing(bundle, docs, hashes):
            bundle["reports"] = [entry for entry in bundle["reports"] if entry["phase"] != "P7"]

        found = codes(self.evaluate(mutate=missing)["blockers"])
        self.assertIn("missing_phase:P7", found)

        def duplicate(bundle, docs, hashes):
            bundle["reports"][7] = copy.deepcopy(bundle["reports"][0])

        found = codes(self.evaluate(mutate=duplicate)["blockers"])
        self.assertIn("duplicate_phase:P1", found)
        self.assertIn("missing_phase:P8", found)

    def test_report_hash_and_candidate_conflicts_rejected(self):
        def bad_hash(bundle, docs, hashes):
            bundle["reports"][1]["sha256"] = "0" * 64

        self.assertIn("evidence_hash_mismatch", codes(self.evaluate(mutate=bad_hash)["blockers"]))

        def conflict(docs):
            docs["report-P5"]["revision"] = "e" * 40
            docs["report-P6"]["imageId"] = "sha256:" + "f" * 64
            docs["report-P7"]["jarSha256"] = "0" * 64
            docs["report-P8"]["configVersion"] = "other-config"

        found = codes(self.evaluate(prepare=conflict)["blockers"])
        self.assertTrue({"revision_conflict", "imageId_conflict", "jarSha256_conflict",
                         "configVersion_conflict"} <= found)

    def test_report_classification_conclusion_checks_and_reviewers_rejected(self):
        def weak_reports(docs):
            docs["report-P1"]["classification"] = "local_synthetic"
            docs["report-P2"]["conclusion"] = "NO-GO"
            docs["report-P3"]["checks"][0]["passed"] = False
            docs["report-P4"]["owner"] = docs["report-P4"]["reviewer"]
            docs["report-P5"]["productionReleaseAuthorized"] = True
            docs["report-P6"]["checks"] = []
            docs["report-P7"]["startedAt"] = "2026-12-22T10:00:00Z"
            docs["report-P7"]["finishedAt"] = "2026-12-22T09:00:00Z"

        found = codes(self.evaluate(prepare=weak_reports)["blockers"])
        self.assertTrue({
            "report_not_target_environment", "report_conclusion_not_positive",
            "report_check_failed", "report_owner_reviewer_not_distinct",
            "evidence_must_not_claim_release_authority", "report_checks_missing",
            "invalid_report_timestamps",
        } <= found)

    def test_report_risks_require_closure_or_written_acceptance(self):
        def risks(docs):
            docs["report-P1"]["risks"] = [
                {"id": "R-HIGH", "severity": "HIGH", "status": "open"},
                {"id": "R-CLOSED", "severity": "MEDIUM", "status": "closed",
                 "closureReference": "FIX-001"},
                {"id": "R-ACCEPTED", "severity": "MEDIUM", "status": "accepted",
                 "acceptanceReference": "RA-2026-001"},
            ]
            docs["report-P2"]["risks"] = [
                {"id": "R-UNACCEPTED", "severity": "LOW", "status": "accepted",
                 "acceptanceReference": "RA-2026-999"},
            ]

        found = codes(self.evaluate(prepare=risks)["blockers"])
        self.assertIn("unclosed_high_risk", found)
        self.assertIn("report_acceptance_reference_unknown", found)

    def test_supply_chain_hash_and_metadata_conflicts_rejected(self):
        def weak(bundle, docs, hashes):
            bundle["supplyChain"]["sbom"]["sha256"] = "0" * 64
            bundle["supplyChain"]["licenseInventory"]["checked"] = False
            bundle["supplyChain"]["sbom"]["unknownLicenses"] = 2
            bundle["supplyChain"]["sbom"]["components"] = 0
            bundle["supplyChain"]["sbom"]["revision"] = "e" * 40

        found = codes(self.evaluate(mutate=weak)["blockers"])
        self.assertTrue({"evidence_hash_mismatch", "license_inventory_not_checked",
                         "sbom_unknown_licenses_present", "invalid_sbom_component_count",
                         "revision_conflict"} <= found)

    def test_path_traversal_and_release_authority_claims_rejected(self):
        def traversal(bundle, docs, hashes):
            bundle["reports"][0]["path"] = "../outside.json"

        self.assertIn("path_outside_bundle", codes(self.evaluate(mutate=traversal)["blockers"]))

        def claimed(bundle, docs, hashes):
            bundle["productionReleaseAuthorized"] = True
            bundle["releaseAuthorization"] = {"granted": True, "reference": None,
                                              "authorizedBy": None, "authorizedAt": None}

        found = codes(self.evaluate(mutate=claimed)["blockers"])
        self.assertIn("evidence_must_not_claim_release_authority", found)
        self.assertIn("invalid_release_authorization", found)

    def test_gate_cli_writes_report_without_release_authorization(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path, bundle, docs = write_bundle(root)
            output_dir = root / "gate-output"
            output = io.StringIO()
            with contextlib.redirect_stdout(output):
                code = self.module.main(["gate", "--bundle", str(path),
                                         "--output-dir", str(output_dir)])
            self.assertEqual(0, code, output.getvalue())
            self.assertIn("RC2_EVIDENCE_GATE_PASSED", output.getvalue())
            report = json.loads((output_dir / "rc2-gate-report.json").read_text(encoding="utf-8"))
            self.assertFalse(report["productionReleaseAuthorized"])
            markdown = (output_dir / "rc2-gate-report.md").read_text(encoding="utf-8")
            for phase in report["phases"]:
                self.assertIn(phase["phase"], markdown)
                self.assertIn(phase["reportSha256"], markdown)


class ResidualRiskTest(unittest.TestCase):
    module = load_module()

    def evaluate(self, mutate_scan=None, mutate_acceptance=None, mutate_policy=None):
        blockers = []
        scan = scan_report()
        acceptance = risk_acceptance()
        policy = risk_policy()
        if mutate_scan:
            mutate_scan(scan)
        if mutate_policy:
            mutate_policy(policy)
        scan_sha = sha(dump(scan))
        acceptance["scanSha256"] = scan_sha
        if mutate_acceptance:
            mutate_acceptance(acceptance, scan_sha)
        evaluated = self.module.parse_utc(EVAL)
        result = self.module.validate_risk_acceptance(scan, acceptance, policy, candidate(),
                                                      scan_sha, evaluated, blockers)
        return result, codes(blockers)

    def test_accepted_medium_and_low_findings_pass(self):
        result, found = self.evaluate()
        self.assertEqual(set(), found)
        self.assertEqual(2, result["acceptedFindings"])

    def test_high_critical_or_unknown_findings_block(self):
        def high(scan):
            scan["findings"].append({"id": "CVE-2026-2001", "package": "libhigh",
                                     "severity": "HIGH"})
            scan["summary"]["high"] = 1

        _, found = self.evaluate(mutate_scan=high)
        self.assertTrue({"blocking_high_finding", "blocking_scan_summary_severity"} <= found)

        def unknown(scan):
            scan["findings"].append({"id": "CVE-2026-2002", "package": "libunknown",
                                     "severity": "NEGLIGIBLE"})
            scan["summary"]["unknown"] = 1

        _, found = self.evaluate(mutate_scan=unknown)
        self.assertIn("unknown_severity_finding", found)

    def test_unaccepted_and_unknown_acceptance_findings_block(self):
        def drop_approval(acceptance, _):
            acceptance["approvals"] = acceptance["approvals"][:1]

        _, found = self.evaluate(mutate_acceptance=drop_approval)
        self.assertIn("unaccepted_residual_finding:CVE-2026-1002", found)

        def unknown_approval(acceptance, _):
            acceptance["approvals"].append(dict(acceptance["approvals"][0],
                                                id="CVE-2026-9999", package="ghost"))

        _, found = self.evaluate(mutate_acceptance=unknown_approval)
        self.assertIn("acceptance_for_unknown_finding", found)

    def test_acceptance_metadata_and_expiry_enforced(self):
        def weak(acceptance, _):
            first = acceptance["approvals"][0]
            first["owner"] = first["reviewer"]
            first["rationale"] = "short"
            first["compensatingControls"] = []
            first["approvalReference"] = ""
            first["expiresAt"] = "2026-12-20T00:00:00Z"
            first["scope"] = "other-image"
            second = acceptance["approvals"][1]
            second["acceptedAt"] = "2027-01-01T00:00:00Z"
            second["expiresAt"] = "2028-01-01T00:00:00Z"

        _, found = self.evaluate(mutate_acceptance=weak)
        self.assertTrue({"invalid_risk_approvers", "missing_risk_rationale",
                         "missing_compensating_controls", "missing_approval_reference",
                         "risk_acceptance_expired", "acceptance_scope_mismatch",
                         "acceptance_not_yet_valid"} <= found)

    def test_acceptance_window_candidate_and_scan_hash_enforced(self):
        def long_window(acceptance, _):
            acceptance["approvals"][0]["expiresAt"] = "2028-12-22T09:00:00Z"
            acceptance["candidate"]["imageId"] = "sha256:" + "0" * 64
            acceptance["scanSha256"] = "0" * 64

        _, found = self.evaluate(mutate_acceptance=long_window)
        self.assertTrue({"acceptance_window_too_long", "imageId_conflict",
                         "risk_acceptance_scan_hash_mismatch"} <= found)

    def test_scan_freshness_summary_and_candidate_enforced(self):
        def stale(scan):
            scan["dbUpdatedAt"] = "2026-12-16T00:00:00Z"
            scan["scannedAt"] = "2026-12-18T00:00:00Z"
            scan["gate"] = "FAIL"
            scan["classification"] = "local_synthetic"
            scan["summary"]["medium"] = 9
            scan["revision"] = "e" * 40

        _, found = self.evaluate(mutate_scan=stale)
        self.assertTrue({"vulnerability_database_too_old", "vulnerability_scan_stale",
                         "vulnerability_gate_not_pass", "vulnerability_scan_not_production",
                         "scan_summary_mismatch", "revision_conflict"} <= found)

    def test_weak_risk_policy_rejected(self):
        def weak(policy):
            policy["classification"] = "example_template"
            policy["blockSeverities"] = ["CRITICAL"]
            policy["acceptedSeverities"] = ["HIGH", "MEDIUM", "LOW"]
            policy["requireWrittenAcceptance"] = False
            policy["requireCompensatingControls"] = False
            policy["maximumAcceptanceDays"] = 3650
            policy["requiredApprovers"] = []

        _, found = self.evaluate(mutate_policy=weak)
        self.assertTrue({"risk_policy_not_production", "weak_risk_policy_block_severities",
                         "weak_risk_policy_accepted_severities",
                         "weak_risk_policy_requireWrittenAcceptance",
                         "weak_risk_policy_requireCompensatingControls",
                         "invalid_risk_policy_acceptance_days",
                         "weak_risk_policy_approvers"} <= found)

    def test_risks_cli_status_and_clean_output(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            scan = scan_report()
            scan_sha = sha(dump(scan))
            acceptance = risk_acceptance()
            acceptance["scanSha256"] = scan_sha
            (root / "scan.json").write_bytes(dump(scan))
            (root / "policy.json").write_bytes(dump(risk_policy()))
            (root / "acceptance.json").write_bytes(dump(acceptance))
            (root / "candidate.json").write_bytes(dump(candidate()))
            output_dir = root / "out"
            output = io.StringIO()
            with contextlib.redirect_stdout(output):
                code = self.module.main([
                    "risks", "--scan", str(root / "scan.json"),
                    "--policy", str(root / "policy.json"),
                    "--acceptance", str(root / "acceptance.json"),
                    "--candidate", str(root / "candidate.json"),
                    "--evaluated-at", EVAL, "--output-dir", str(output_dir),
                ])
            self.assertEqual(0, code, output.getvalue())
            report = json.loads((output_dir / "risk-report.json").read_text(encoding="utf-8"))
            self.assertEqual("RESIDUAL_RISK_ACCEPTED", report["status"])
            self.assertFalse(report["productionReleaseAuthorized"])


class FormalSigningTest(unittest.TestCase):
    module = load_module()

    def evaluate(self, mutate_evidence=None, mutate_policy=None):
        blockers = []
        evidence = signature_evidence()
        policy = signing_policy()
        if mutate_evidence:
            mutate_evidence(evidence)
        if mutate_policy:
            mutate_policy(policy)
        result = self.module.validate_signing_evidence(
            evidence, policy, candidate(), self.module.parse_utc(EVAL), blockers)
        return result, codes(blockers)

    def test_hardware_kms_positive_and_negative_verification_pass(self):
        result, found = self.evaluate()
        self.assertEqual(set(), found)
        self.assertEqual("FORMAL_SIGNING_VERIFIED", result["status"])
        self.assertEqual("rekor", result["transparencyMode"])

    def test_loopback_tag_and_unallowed_registry_rejected(self):
        def weak(evidence):
            evidence["signatureReference"] = "127.0.0.1:5000/platform:rc2"
            evidence["registry"]["host"] = "127.0.0.1:5000"

        _, found = self.evaluate(mutate_evidence=weak)
        self.assertTrue({"signature_reference_not_immutable",
                         "registry_is_loopback", "registry_not_allowed"} <= found)

        def other_registry(evidence):
            evidence["signatureReference"] = "docker.io/other/platform@" + IMG
            evidence["registry"]["host"] = "docker.io"
            evidence["registry"]["repository"] = "other/platform"
            evidence["registry"]["transport"] = "http"
            evidence["registry"]["immutableDigest"] = False

        _, found = self.evaluate(mutate_evidence=other_registry)
        self.assertTrue({"registry_transport_not_https", "registry_not_immutable_digest",
                         "registry_not_allowed"} <= found)

    def test_digest_and_payload_binding_enforced(self):
        def mismatch(evidence):
            evidence["signatureReference"] = "registry.example.internal/platform@sha256:" + "e" * 64
            evidence["payload"]["digest"] = "sha256:" + "e" * 64
            evidence["verification"]["positive"]["verifiedDigest"] = "sha256:" + "e" * 64

        _, found = self.evaluate(mutate_evidence=mismatch)
        self.assertTrue({"signature_digest_candidate_mismatch", "payload_digest_mismatch",
                         "positive_verification_digest_mismatch"} <= found)

    def test_software_keys_weak_algorithm_and_key_reuse_rejected(self):
        def weak(evidence):
            evidence["signer"]["hardwareBacked"] = False
            evidence["signer"]["provider"] = "local-file-key"
            evidence["signer"]["algorithm"] = "RSA_SHA1"
            evidence["verification"]["negative"]["wrongKeyId"] = evidence["signer"]["keyId"]

        _, found = self.evaluate(mutate_evidence=weak)
        self.assertTrue({"signer_not_hardware_backed", "signer_provider_not_allowed",
                         "signer_algorithm_not_allowed",
                         "negative_verification_used_same_key"} <= found)

    def test_positive_and_negative_verifications_required(self):
        def weak(evidence):
            positive = evidence["verification"]["positive"]
            positive["exitCode"] = 1
            positive["policyReference"] = ""
            negative = evidence["verification"]["negative"]
            negative["exitCode"] = 0
            negative["expectedFailure"] = False
            negative["reason"] = ""
            negative["verifiedAt"] = "2026-12-23T00:00:00Z"

        _, found = self.evaluate(mutate_evidence=weak)
        self.assertTrue({"positive_verification_failed", "missing_verification_policy_reference",
                         "negative_verification_not_expected_failure",
                         "negative_verification_did_not_fail", "missing_negative_verification_reason",
                         "invalid_negative_verification_time"} <= found)

    def test_transparency_rekor_and_offline_policy_required(self):
        def bad_rekor(evidence):
            evidence["transparency"]["logUrl"] = "http://rekor.example.internal"
            evidence["transparency"]["entryUuid"] = ""

        _, found = self.evaluate(mutate_evidence=bad_rekor)
        self.assertTrue({"transparency_log_url_invalid", "missing_transparency_entry"} <= found)

        def offline(evidence):
            evidence["transparency"] = {"mode": "approved_offline"}

        _, found = self.evaluate(mutate_evidence=offline)
        self.assertTrue({"missing_offline_policy_approval", "missing_offline_policy_approver",
                         "invalid_offline_policy_approval_time"} <= found)

        def valid_offline(evidence):
            evidence["transparency"] = {
                "mode": "approved_offline", "approvalReference": "OFFLINE-POLICY-001",
                "approvedBy": "安全负责人", "approvedAt": "2026-12-22T10:40:00Z",
            }

        result, found = self.evaluate(mutate_evidence=valid_offline)
        self.assertEqual(set(), found)
        self.assertEqual("FORMAL_SIGNING_VERIFIED", result["status"])

    def test_signature_age_and_approvals_enforced(self):
        def old(evidence):
            evidence["signedAt"] = "2026-12-01T10:00:00Z"
            evidence["verifiedAt"] = "2026-12-01T11:00:00Z"
            evidence["verification"]["positive"]["verifiedAt"] = "2026-12-01T11:00:00Z"
            evidence["transparency"]["includedAt"] = "2026-12-01T10:31:00Z"
            evidence["approvals"] = [evidence["approvals"][0]]

        _, found = self.evaluate(mutate_evidence=old)
        self.assertTrue({"signature_too_old", "insufficient_signing_approvals",
                         "missing_signing_approval_role:release_owner"} <= found)

        def duplicate(docs):
            docs["approvals"] = [
                {"name": "同一人", "role": "security_owner", "approvedAt": "2026-12-22T11:30:00Z"},
                {"name": "同一人", "role": "release_owner", "approvedAt": "2026-12-22T11:35:00Z"},
            ]

        _, found = self.evaluate(mutate_evidence=duplicate)
        self.assertIn("duplicate_signing_approver", found)

    def test_weak_signing_policy_rejected(self):
        def weak(policy):
            policy["classification"] = "example_template"
            policy["allowedRegistries"] = []
            policy["allowedTransports"] = ["http", "https"]
            policy["forbidLoopbackRegistry"] = False
            policy["requireHardwareBackedKey"] = False
            policy["allowedKeyProviders"] = ["local-file-key"]
            policy["allowedAlgorithms"] = ["RSA_SHA1"]
            policy["transparencyModes"] = []
            policy["requireNegativeVerification"] = False
            policy["maximumSignatureAgeHours"] = 10000
            policy["minimumApprovals"] = 1
            policy["requiredRoles"] = []

        _, found = self.evaluate(mutate_policy=weak)
        self.assertTrue({"signing_policy_not_production", "invalid_allowed_registries",
                         "weak_signing_transport_policy", "weak_signing_policy_forbidLoopbackRegistry",
                         "weak_signing_policy_requireHardwareBackedKey", "weak_key_provider_policy",
                         "weak_signing_algorithm_policy", "invalid_transparency_modes",
                         "weak_signing_policy_requireNegativeVerification",
                         "invalid_signature_age_limit", "weak_signing_approval_requirement",
                         "invalid_required_roles"} <= found)

    def test_signing_cli_status_and_outputs(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "evidence.json").write_bytes(dump(signature_evidence()))
            (root / "policy.json").write_bytes(dump(signing_policy()))
            (root / "candidate.json").write_bytes(dump(candidate()))
            output_dir = root / "out"
            output = io.StringIO()
            with contextlib.redirect_stdout(output):
                code = self.module.main([
                    "signing", "--evidence", str(root / "evidence.json"),
                    "--policy", str(root / "policy.json"),
                    "--candidate", str(root / "candidate.json"),
                    "--evaluated-at", EVAL, "--output-dir", str(output_dir),
                ])
            self.assertEqual(0, code, output.getvalue())
            report = json.loads((output_dir / "signing-report.json").read_text(encoding="utf-8"))
            self.assertEqual("FORMAL_SIGNING_VERIFIED", report["status"])
            self.assertFalse(report["productionReleaseAuthorized"])


if __name__ == "__main__":
    unittest.main()
