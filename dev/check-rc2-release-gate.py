#!/usr/bin/env python3
"""Fail-closed RC2 evidence aggregation, residual risk and formal signing checks."""
from __future__ import annotations

import argparse
import datetime
import hashlib
import json
import math
import re
import stat
import sys
import urllib.parse
from pathlib import Path

SCHEMA_VERSION = 1
MAX_JSON_BYTES = 5_242_880
PHASES = tuple(f"P{index}" for index in range(1, 9))
POSITIVE_CONCLUSIONS = ("GO", "PASS")
SEVERITIES = ("CRITICAL", "HIGH", "MEDIUM", "LOW")
SAFE_LABEL = re.compile(r"[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,127}")
SAFE_TEXT = re.compile(r"[A-Za-z0-9][A-Za-z0-9._:/@+ ()-]{0,255}")
SAFE_ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
SHA256_HEX = re.compile(r"[0-9a-f]{64}")
SHA256_DIGEST = re.compile(r"sha256:[0-9a-f]{64}")
REVISION = re.compile(r"[0-9a-f]{40}")
PRIVATE_KEY_MARKERS = (b"PRIVATE KEY-----", b"BEGIN RSA PRIVATE KEY", b"BEGIN EC PRIVATE KEY")

STRONG_SIGNING_ALGORITHMS = ("ECDSA_P256_SHA256", "RSA_PSS_SHA256", "ED25519")
HARDWARE_KEY_PROVIDERS = ("pkcs11-hsm", "cloud-kms-hsm", "aws-kms", "gcp-kms", "azure-kcvp")
ALLOWED_OCI_MEDIA_TYPES = (
    "application/vnd.oci.image.manifest.v1+json",
    "application/vnd.oci.image.index.v1+json",
    "application/vnd.docker.distribution.manifest.v2+json",
)


def add(blockers, code, field):
    blockers.append({"code": code, "field": field})


def safe_text(value, pattern=SAFE_LABEL, minimum=1, maximum=128):
    return (isinstance(value, str) and minimum <= len(value) <= maximum
            and bool(pattern.fullmatch(value)))


def safe_person(value):
    return (isinstance(value, str) and 1 <= len(value) <= 128
            and value == value.strip() and value.isprintable()
            and "`" not in value and "<" not in value and ">" not in value)


def safe_rationale(value):
    return (isinstance(value, str) and 10 <= len(value) <= 2000
            and value == value.strip() and value.isprintable())


def finite_number(value):
    return (isinstance(value, (int, float)) and not isinstance(value, bool)
            and math.isfinite(value))


def integer(value):
    return isinstance(value, int) and not isinstance(value, bool)


def utc_now():
    return datetime.datetime.now(datetime.timezone.utc).replace(microsecond=0)


def parse_utc(value):
    if not isinstance(value, str) or len(value) > 64:
        return None
    try:
        parsed = datetime.datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        return None
    if parsed.tzinfo is None or parsed.utcoffset() != datetime.timedelta(0):
        return None
    return parsed


def is_loopback_host(host):
    if not host:
        return True
    normalized = host.lower().strip("[]")
    if normalized == "localhost" or normalized.endswith(".localhost"):
        return True
    return normalized in ("127.0.0.1", "::1", "0.0.0.0", "::") or normalized.startswith("127.")


def https_root(value):
    if not isinstance(value, str) or not value or value != value.strip() or len(value) > 512:
        return False
    try:
        parsed = urllib.parse.urlsplit(value)
        port = parsed.port
    except ValueError:
        return False
    if (parsed.scheme.lower() != "https" or not parsed.hostname
            or parsed.username is not None or parsed.password is not None
            or parsed.query or parsed.fragment or parsed.path not in ("", "/")
            or "*" in parsed.hostname or is_loopback_host(parsed.hostname)):
        return False
    return port is None or 1 <= port <= 65535


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def load_json_file(path, blockers, field, require_under=None):
    candidate = Path(path)
    try:
        if require_under is not None:
            base = Path(require_under).resolve()
            resolved = candidate.resolve()
            if resolved != base and base not in resolved.parents:
                add(blockers, "path_outside_bundle", field)
                return None
            candidate = resolved
        metadata = candidate.lstat()
        if (not stat.S_ISREG(metadata.st_mode) or candidate.is_symlink()
                or metadata.st_size > MAX_JSON_BYTES):
            add(blockers, "evidence_file_invalid", field)
            return None
        raw = candidate.read_bytes()
        if any(marker in raw for marker in PRIVATE_KEY_MARKERS):
            add(blockers, "private_key_material_in_evidence", field)
            return None
        document = json.loads(raw.decode("utf-8"))
    except (OSError, UnicodeError, json.JSONDecodeError):
        add(blockers, "evidence_file_unreadable", field)
        return None
    if not isinstance(document, dict):
        add(blockers, "evidence_file_not_object", field)
        return None
    return document, sha256_bytes(raw)


def validate_candidate(candidate, blockers, field="candidate"):
    if not isinstance(candidate, dict):
        add(blockers, "missing_candidate", field)
        return
    if not isinstance(candidate.get("revision"), str) or not REVISION.fullmatch(candidate["revision"]):
        add(blockers, "invalid_candidate_revision", field + ".revision")
    if not isinstance(candidate.get("imageId"), str) or not SHA256_DIGEST.fullmatch(candidate["imageId"]):
        add(blockers, "invalid_candidate_image_digest", field + ".imageId")
    if not isinstance(candidate.get("jarSha256"), str) or not SHA256_HEX.fullmatch(candidate["jarSha256"]):
        add(blockers, "invalid_candidate_jar_sha256", field + ".jarSha256")
    if not safe_text(candidate.get("configVersion")):
        add(blockers, "invalid_candidate_config_version", field + ".configVersion")
    if candidate.get("cleanSource") is not True:
        add(blockers, "candidate_source_not_clean", field + ".cleanSource")


def bind_candidate(record, candidate, blockers, field):
    if not isinstance(record, dict) or not isinstance(candidate, dict):
        return False
    matches = True
    for key in ("revision", "imageId", "jarSha256", "configVersion"):
        if record.get(key) != candidate.get(key):
            add(blockers, f"{key}_conflict", f"{field}.{key}")
            matches = False
    return matches


def validate_report(report, phase, candidate, blockers):
    field = f"reports.{phase}"
    if not isinstance(report, dict):
        add(blockers, "report_not_object", field)
        return None
    if report.get("schemaVersion") != SCHEMA_VERSION:
        add(blockers, "unsupported_report_schema", field + ".schemaVersion")
    if report.get("phase") != phase:
        add(blockers, "report_phase_mismatch", field + ".phase")
    if report.get("classification") != "target_environment":
        add(blockers, "report_not_target_environment", field + ".classification")
    if report.get("productionReleaseAuthorized") is True:
        add(blockers, "evidence_must_not_claim_release_authority", field + ".productionReleaseAuthorized")
    bind_candidate(report, candidate, blockers, field)
    started = parse_utc(report.get("startedAt"))
    finished = parse_utc(report.get("finishedAt"))
    if started is None or finished is None or finished < started:
        add(blockers, "invalid_report_timestamps", field)
    owner = report.get("owner")
    reviewer = report.get("reviewer")
    if not safe_person(owner):
        add(blockers, "missing_report_owner", field + ".owner")
    if not safe_person(reviewer):
        add(blockers, "missing_report_reviewer", field + ".reviewer")
    if safe_person(owner) and safe_person(reviewer) and owner == reviewer:
        add(blockers, "report_owner_reviewer_not_distinct", field + ".reviewer")
    conclusion = report.get("conclusion")
    if conclusion not in POSITIVE_CONCLUSIONS:
        add(blockers, "report_conclusion_not_positive", field + ".conclusion")
    checks = report.get("checks")
    if not isinstance(checks, list) or not checks or len(checks) > 256:
        add(blockers, "report_checks_missing", field + ".checks")
    else:
        seen_checks = set()
        for index, check in enumerate(checks):
            check_field = f"{field}.checks[{index}]"
            if not isinstance(check, dict) or not safe_text(check.get("name")):
                add(blockers, "invalid_report_check", check_field)
                continue
            if check["name"] in seen_checks:
                add(blockers, "duplicate_report_check", check_field + ".name")
            seen_checks.add(check["name"])
            if check.get("passed") is not True:
                add(blockers, "report_check_failed", check_field + ".passed")
            digest = check.get("evidenceSha256")
            if digest is not None and (not isinstance(digest, str) or not SHA256_HEX.fullmatch(digest)):
                add(blockers, "invalid_check_evidence_hash", check_field + ".evidenceSha256")
    risks = report.get("risks", [])
    if not isinstance(risks, list) or len(risks) > 256:
        add(blockers, "invalid_report_risks", field + ".risks")
        risks = []
    accepted_references = set()
    for index, risk in enumerate(risks):
        risk_field = f"{field}.risks[{index}]"
        if not isinstance(risk, dict):
            add(blockers, "invalid_report_risk", risk_field)
            continue
        severity = str(risk.get("severity", "")).upper()
        status = risk.get("status")
        if severity not in SEVERITIES or status not in ("closed", "accepted", "open"):
            add(blockers, "invalid_report_risk", risk_field)
            continue
        if severity in ("CRITICAL", "HIGH"):
            if status != "closed" or not safe_text(risk.get("closureReference")):
                add(blockers, "unclosed_high_risk", risk_field)
        elif status == "closed":
            if not safe_text(risk.get("closureReference")):
                add(blockers, "missing_risk_closure_reference", risk_field)
        elif status == "accepted":
            reference = risk.get("acceptanceReference")
            if not safe_text(reference):
                add(blockers, "missing_risk_acceptance_reference", risk_field)
            else:
                accepted_references.add(reference)
        else:
            add(blockers, "open_report_risk", risk_field)
    return {
        "phase": phase,
        "owner": owner,
        "reviewer": reviewer,
        "conclusion": conclusion,
        "startedAt": report.get("startedAt"),
        "finishedAt": report.get("finishedAt"),
        "checkCount": len(checks) if isinstance(checks, list) else 0,
        "acceptedRiskReferences": sorted(accepted_references),
    }


def validate_risk_policy(policy, blockers, field="riskPolicy"):
    if not isinstance(policy, dict) or policy.get("schemaVersion") != SCHEMA_VERSION:
        add(blockers, "invalid_risk_policy", field)
        return False
    ok = True
    if policy.get("classification") != "target_production":
        add(blockers, "risk_policy_not_production", field + ".classification")
        ok = False
    blocked = policy.get("blockSeverities")
    accepted = policy.get("acceptedSeverities")
    if (not isinstance(blocked, list) or not {"CRITICAL", "HIGH"}.issubset(set(blocked))
            or any(item not in SEVERITIES for item in blocked)):
        add(blockers, "weak_risk_policy_block_severities", field + ".blockSeverities")
        ok = False
    if (not isinstance(accepted, list) or not accepted
            or any(item not in ("MEDIUM", "LOW") for item in accepted)):
        add(blockers, "weak_risk_policy_accepted_severities", field + ".acceptedSeverities")
        ok = False
    if isinstance(blocked, list) and isinstance(accepted, list) and set(blocked) & set(accepted):
        add(blockers, "conflicting_risk_policy_severities", field)
        ok = False
    for key in ("requireWrittenAcceptance", "requireCompensatingControls"):
        if policy.get(key) is not True:
            add(blockers, f"weak_risk_policy_{key}", f"{field}.{key}")
            ok = False
    days = policy.get("maximumAcceptanceDays")
    if not integer(days) or not (1 <= days <= 365):
        add(blockers, "invalid_risk_policy_acceptance_days", field + ".maximumAcceptanceDays")
        ok = False
    hours = policy.get("maximumScanDatabaseAgeHours")
    if not integer(hours) or not (1 <= hours <= 168):
        add(blockers, "invalid_risk_policy_database_age", field + ".maximumScanDatabaseAgeHours")
        ok = False
    scan_age = policy.get("maximumScanAgeHours")
    if not integer(scan_age) or not (1 <= scan_age <= 720):
        add(blockers, "invalid_risk_policy_scan_age", field + ".maximumScanAgeHours")
        ok = False
    if policy.get("requiredApprovers") != ["owner", "reviewer"]:
        add(blockers, "weak_risk_policy_approvers", field + ".requiredApprovers")
        ok = False
    return ok


def validate_risk_acceptance(scan, acceptance, policy, candidate, scan_sha, evaluated_at, blockers):
    validate_risk_policy(policy, blockers)
    scan_field = "vulnerabilities"
    if not isinstance(scan, dict):
        add(blockers, "missing_vulnerability_scan", scan_field)
        return {"status": "RESIDUAL_RISK_BLOCKED"}
    if scan.get("schemaVersion") != SCHEMA_VERSION or scan.get("classification") != "target_production":
        add(blockers, "vulnerability_scan_not_production", scan_field)
    if not safe_text(scan.get("toolVersion")):
        add(blockers, "missing_scan_tool_version", scan_field + ".toolVersion")
    if scan.get("gate") != "PASS":
        add(blockers, "vulnerability_gate_not_pass", scan_field + ".gate")
    bind_candidate(scan, candidate, blockers, scan_field)
    db_updated = parse_utc(scan.get("dbUpdatedAt"))
    scanned_at = parse_utc(scan.get("scannedAt"))
    if db_updated is None or scanned_at is None or db_updated > scanned_at:
        add(blockers, "invalid_scan_timestamps", scan_field)
    elif isinstance(policy, dict) and integer(policy.get("maximumScanDatabaseAgeHours")):
        if (scanned_at - db_updated).total_seconds() > policy["maximumScanDatabaseAgeHours"] * 3600:
            add(blockers, "vulnerability_database_too_old", scan_field + ".dbUpdatedAt")
    if scanned_at is not None and evaluated_at is not None:
        if scanned_at > evaluated_at:
            add(blockers, "scan_in_future", scan_field + ".scannedAt")
        elif isinstance(policy, dict) and integer(policy.get("maximumScanAgeHours")):
            if (evaluated_at - scanned_at).total_seconds() > policy["maximumScanAgeHours"] * 3600:
                add(blockers, "vulnerability_scan_stale", scan_field + ".scannedAt")
    summary = scan.get("summary")
    findings = scan.get("findings")
    counts = {severity: 0 for severity in SEVERITIES}
    counts["UNKNOWN"] = 0
    normalized_findings = []
    if not isinstance(findings, list) or len(findings) > 20_000:
        add(blockers, "invalid_scan_findings", scan_field + ".findings")
        findings = []
    for index, finding in enumerate(findings):
        finding_field = f"{scan_field}.findings[{index}]"
        if not isinstance(finding, dict):
            add(blockers, "invalid_scan_finding", finding_field)
            continue
        finding_id = finding.get("id")
        package = finding.get("package")
        severity = str(finding.get("severity", "")).upper()
        if not safe_text(finding_id, SAFE_ID, 3, 128) or not safe_text(package, SAFE_LABEL, 1, 128):
            add(blockers, "invalid_scan_finding", finding_field)
            continue
        if severity not in SEVERITIES:
            counts["UNKNOWN"] += 1
            add(blockers, "unknown_severity_finding", finding_field)
            continue
        counts[severity] += 1
        normalized_findings.append({"id": finding_id, "package": package, "severity": severity})
        if severity in ("CRITICAL", "HIGH"):
            add(blockers, f"blocking_{severity.lower()}_finding", f"{finding_field}.{finding_id}")
    if not isinstance(summary, dict):
        add(blockers, "missing_scan_summary", scan_field + ".summary")
    else:
        for key in ("critical", "high", "medium", "low"):
            value = summary.get(key)
            if not integer(value) or value < 0 or value != counts[key.upper()]:
                add(blockers, "scan_summary_mismatch", f"{scan_field}.summary.{key}")
        unknown = summary.get("unknown", 0)
        if not integer(unknown) or unknown < 0 or unknown != counts["UNKNOWN"]:
            add(blockers, "scan_summary_mismatch", f"{scan_field}.summary.unknown")
        if summary.get("critical") != 0 or summary.get("high") != 0:
            add(blockers, "blocking_scan_summary_severity", scan_field + ".summary")
    if not isinstance(acceptance, dict):
        add(blockers, "missing_risk_acceptance", "riskAcceptance")
        return {"status": "RESIDUAL_RISK_BLOCKED", "counts": counts}
    if acceptance.get("schemaVersion") != SCHEMA_VERSION:
        add(blockers, "unsupported_acceptance_schema", "riskAcceptance.schemaVersion")
    if acceptance.get("classification") != "target_production":
        add(blockers, "risk_acceptance_not_production", "riskAcceptance.classification")
    bind_candidate(acceptance.get("candidate"), candidate, blockers, "riskAcceptance.candidate")
    if not isinstance(acceptance.get("scanSha256"), str) or acceptance.get("scanSha256") != scan_sha:
        add(blockers, "risk_acceptance_scan_hash_mismatch", "riskAcceptance.scanSha256")
    acceptance_time = parse_utc(acceptance.get("evaluatedAt"))
    if acceptance_time is None:
        add(blockers, "invalid_acceptance_time", "riskAcceptance.evaluatedAt")
    elif evaluated_at is not None and acceptance_time > evaluated_at:
        add(blockers, "acceptance_in_future", "riskAcceptance.evaluatedAt")
    elif evaluated_at is not None and abs((evaluated_at - acceptance_time).total_seconds()) > 86400:
        add(blockers, "acceptance_time_mismatch", "riskAcceptance.evaluatedAt")
    approvals = acceptance.get("approvals")
    if not isinstance(approvals, list) or len(approvals) > 20_000:
        add(blockers, "invalid_risk_approvals", "riskAcceptance.approvals")
        approvals = []
    known = {(item["id"], item["package"]): item["severity"] for item in normalized_findings}
    covered = set()
    accepted_ids = set()
    for index, approval in enumerate(approvals):
        field = f"riskAcceptance.approvals[{index}]"
        if not isinstance(approval, dict):
            add(blockers, "invalid_risk_approval", field)
            continue
        finding_id = approval.get("id")
        package = approval.get("package")
        severity = str(approval.get("severity", "")).upper()
        key = (finding_id, package)
        if key not in known:
            add(blockers, "acceptance_for_unknown_finding", field)
            continue
        if known[key] != severity or severity not in ("MEDIUM", "LOW"):
            add(blockers, "acceptance_severity_mismatch", field + ".severity")
            continue
        if key in covered:
            add(blockers, "duplicate_risk_acceptance", field)
            continue
        covered.add(key)
        if not safe_text(approval.get("approvalReference")):
            add(blockers, "missing_approval_reference", field + ".approvalReference")
        else:
            accepted_ids.add(approval["approvalReference"])
        owner, reviewer = approval.get("owner"), approval.get("reviewer")
        if not safe_person(owner) or not safe_person(reviewer) or owner == reviewer:
            add(blockers, "invalid_risk_approvers", field)
        if not safe_rationale(approval.get("rationale")):
            add(blockers, "missing_risk_rationale", field + ".rationale")
        controls = approval.get("compensatingControls")
        if (not isinstance(controls, list) or not (1 <= len(controls) <= 10)
                or any(not safe_rationale(control) and not safe_text(control, SAFE_TEXT, 3, 500)
                       for control in controls)):
            add(blockers, "missing_compensating_controls", field + ".compensatingControls")
        accepted_at = parse_utc(approval.get("acceptedAt"))
        expires_at = parse_utc(approval.get("expiresAt"))
        if accepted_at is None or expires_at is None:
            add(blockers, "invalid_acceptance_window", field)
        else:
            if acceptance_time is not None and accepted_at > acceptance_time:
                add(blockers, "acceptance_not_yet_valid", field + ".acceptedAt")
            if acceptance_time is not None and expires_at <= acceptance_time:
                add(blockers, "risk_acceptance_expired", field + ".expiresAt")
            if expires_at <= accepted_at:
                add(blockers, "invalid_acceptance_window", field + ".expiresAt")
            elif isinstance(policy, dict) and integer(policy.get("maximumAcceptanceDays")):
                if (expires_at - accepted_at).total_seconds() > policy["maximumAcceptanceDays"] * 86400:
                    add(blockers, "acceptance_window_too_long", field + ".expiresAt")
        scope = approval.get("scope")
        if (not isinstance(scope, str) or not isinstance(candidate, dict)
                or not isinstance(candidate.get("imageId"), str) or candidate["imageId"] not in scope
                or not isinstance(candidate.get("revision"), str) or candidate["revision"] not in scope):
            add(blockers, "acceptance_scope_mismatch", field + ".scope")
    for key in known:
        if key not in covered:
            add(blockers, f"unaccepted_residual_finding:{key[0]}", f"riskAcceptance.approvals.{key[0]}")
    return {
        "status": "RESIDUAL_RISK_ACCEPTED" if not blockers else "RESIDUAL_RISK_BLOCKED",
        "counts": counts,
        "acceptedFindings": len(covered),
        "acceptedRiskIds": sorted(accepted_ids),
        "approvalCount": len(approvals),
    }


def validate_signing_policy(policy, blockers, field="signingPolicy"):
    if not isinstance(policy, dict) or policy.get("schemaVersion") != SCHEMA_VERSION:
        add(blockers, "invalid_signing_policy", field)
        return False
    ok = True
    if policy.get("classification") != "target_production":
        add(blockers, "signing_policy_not_production", field + ".classification")
        ok = False
    registries = policy.get("allowedRegistries")
    if (not isinstance(registries, list) or not registries or len(registries) > 32
            or any(not safe_text(item) or "://" in item or "@" in item for item in registries)):
        add(blockers, "invalid_allowed_registries", field + ".allowedRegistries")
        ok = False
    if policy.get("allowedTransports") != ["https"]:
        add(blockers, "weak_signing_transport_policy", field + ".allowedTransports")
        ok = False
    for key in ("forbidLoopbackRegistry", "requireImmutableDigestReference", "requireHardwareBackedKey",
                "requireTransparency", "requireNegativeVerification", "requirePayloadDigestMatch"):
        if policy.get(key) is not True:
            add(blockers, f"weak_signing_policy_{key}", f"{field}.{key}")
            ok = False
    providers = policy.get("allowedKeyProviders")
    if (not isinstance(providers, list) or not providers
            or any(item not in HARDWARE_KEY_PROVIDERS for item in providers)):
        add(blockers, "weak_key_provider_policy", field + ".allowedKeyProviders")
        ok = False
    algorithms = policy.get("allowedAlgorithms")
    if (not isinstance(algorithms, list) or not algorithms
            or any(item not in STRONG_SIGNING_ALGORITHMS for item in algorithms)):
        add(blockers, "weak_signing_algorithm_policy", field + ".allowedAlgorithms")
        ok = False
    modes = policy.get("transparencyModes")
    if (not isinstance(modes, list) or not modes
            or any(item not in ("rekor", "approved_offline") for item in modes)):
        add(blockers, "invalid_transparency_modes", field + ".transparencyModes")
        ok = False
    age = policy.get("maximumSignatureAgeHours")
    if not integer(age) or not (1 <= age <= 720):
        add(blockers, "invalid_signature_age_limit", field + ".maximumSignatureAgeHours")
        ok = False
    approvals = policy.get("minimumApprovals")
    if not integer(approvals) or not (2 <= approvals <= 10):
        add(blockers, "weak_signing_approval_requirement", field + ".minimumApprovals")
        ok = False
    roles = policy.get("requiredRoles")
    if (not isinstance(roles, list) or not roles or len(set(roles)) != len(roles)
            or any(not safe_text(role) for role in roles)):
        add(blockers, "invalid_required_roles", field + ".requiredRoles")
        ok = False
    return ok


def validate_signing_evidence(evidence, policy, candidate, evaluated_at, blockers):
    validate_signing_policy(policy, blockers)
    field = "signature"
    if not isinstance(evidence, dict):
        add(blockers, "missing_signature_evidence", field)
        return {"status": "FORMAL_SIGNING_BLOCKED"}
    if evidence.get("schemaVersion") != SCHEMA_VERSION or evidence.get("classification") != "target_production":
        add(blockers, "signature_evidence_not_production", field)
    if evidence.get("productionReleaseAuthorized") is True:
        add(blockers, "evidence_must_not_claim_release_authority", field + ".productionReleaseAuthorized")
    bind_candidate(evidence.get("candidate"), candidate, blockers, field + ".candidate")
    reference = evidence.get("signatureReference")
    match = (re.fullmatch(r"([^/@\s]+)/([^@\s]+)@(sha256:[0-9a-f]{64})", reference)
             if isinstance(reference, str) else None)
    registry = evidence.get("registry")
    if match is None:
        add(blockers, "signature_reference_not_immutable", field + ".signatureReference")
    if not isinstance(registry, dict):
        add(blockers, "missing_registry_metadata", field + ".registry")
    else:
        registry_host = registry.get("host")
        registry_repository = registry.get("repository")
        if not safe_text(registry_host) or not safe_text(registry_repository):
            add(blockers, "invalid_registry_metadata", field + ".registry")
        else:
            if is_loopback_host(registry_host):
                add(blockers, "registry_is_loopback", field + ".registry.host")
            if isinstance(policy, dict) and isinstance(policy.get("allowedRegistries"), list):
                allowed = policy["allowedRegistries"]
                if (f"{registry_host}/{registry_repository}" not in allowed
                        and registry_host not in allowed):
                    add(blockers, "registry_not_allowed", field + ".registry.host")
        if registry.get("transport") != "https":
            add(blockers, "registry_transport_not_https", field + ".registry.transport")
        if registry.get("immutableDigest") is not True:
            add(blockers, "registry_not_immutable_digest", field + ".registry.immutableDigest")
        if match is not None:
            host, repository, digest = match.groups()
            if registry.get("host") != host or registry.get("repository") != repository:
                add(blockers, "signature_reference_registry_mismatch", field + ".signatureReference")
            if isinstance(candidate, dict) and digest != candidate.get("imageId"):
                add(blockers, "signature_digest_candidate_mismatch", field + ".signatureReference")
    signed_at = parse_utc(evidence.get("signedAt"))
    verified_at = parse_utc(evidence.get("verifiedAt"))
    if signed_at is None or verified_at is None or verified_at < signed_at:
        add(blockers, "invalid_signature_timestamps", field)
    elif evaluated_at is not None:
        if verified_at > evaluated_at:
            add(blockers, "signature_in_future", field + ".verifiedAt")
        elif isinstance(policy, dict) and integer(policy.get("maximumSignatureAgeHours")):
            if (evaluated_at - verified_at).total_seconds() > policy["maximumSignatureAgeHours"] * 3600:
                add(blockers, "signature_too_old", field + ".verifiedAt")
    signer = evidence.get("signer")
    if not isinstance(signer, dict):
        add(blockers, "missing_signer", field + ".signer")
    else:
        if isinstance(policy, dict) and signer.get("provider") not in policy.get("allowedKeyProviders", []):
            add(blockers, "signer_provider_not_allowed", field + ".signer.provider")
        if signer.get("hardwareBacked") is not True:
            add(blockers, "signer_not_hardware_backed", field + ".signer.hardwareBacked")
        if isinstance(policy, dict) and signer.get("algorithm") not in policy.get("allowedAlgorithms", []):
            add(blockers, "signer_algorithm_not_allowed", field + ".signer.algorithm")
        for key in ("keyReference", "keyId"):
            if not safe_text(signer.get(key)):
                add(blockers, "invalid_signer_key", field + f".signer.{key}")
    transparency = evidence.get("transparency")
    if not isinstance(transparency, dict):
        add(blockers, "missing_transparency", field + ".transparency")
    else:
        mode = transparency.get("mode")
        if isinstance(policy, dict) and mode not in policy.get("transparencyModes", []):
            add(blockers, "transparency_mode_not_allowed", field + ".transparency.mode")
        if mode == "rekor":
            if not https_root(transparency.get("logUrl")):
                add(blockers, "transparency_log_url_invalid", field + ".transparency.logUrl")
            if not safe_text(transparency.get("entryUuid")):
                add(blockers, "missing_transparency_entry", field + ".transparency.entryUuid")
            included = parse_utc(transparency.get("includedAt"))
            if included is None or (signed_at is not None and included < signed_at) \
                    or (verified_at is not None and included > verified_at):
                add(blockers, "invalid_transparency_time", field + ".transparency.includedAt")
        elif mode == "approved_offline":
            if not safe_text(transparency.get("approvalReference")):
                add(blockers, "missing_offline_policy_approval", field + ".transparency.approvalReference")
            if not safe_person(transparency.get("approvedBy")):
                add(blockers, "missing_offline_policy_approver", field + ".transparency.approvedBy")
            approved_at = parse_utc(transparency.get("approvedAt"))
            if approved_at is None or (verified_at is not None and approved_at > verified_at):
                add(blockers, "invalid_offline_policy_approval_time", field + ".transparency.approvedAt")
        else:
            add(blockers, "invalid_transparency_mode", field + ".transparency.mode")
    payload = evidence.get("payload")
    if not isinstance(payload, dict):
        add(blockers, "missing_signed_payload", field + ".payload")
    else:
        if payload.get("mediaType") not in ALLOWED_OCI_MEDIA_TYPES:
            add(blockers, "invalid_payload_media_type", field + ".payload.mediaType")
        if not isinstance(candidate, dict) or payload.get("digest") != candidate.get("imageId"):
            add(blockers, "payload_digest_mismatch", field + ".payload.digest")
    verification = evidence.get("verification")
    if not isinstance(verification, dict):
        add(blockers, "missing_verification", field + ".verification")
    else:
        positive = verification.get("positive")
        if not isinstance(positive, dict):
            add(blockers, "missing_positive_verification", field + ".verification.positive")
        else:
            if positive.get("exitCode") != 0:
                add(blockers, "positive_verification_failed", field + ".verification.positive.exitCode")
            if not isinstance(candidate, dict) or positive.get("verifiedDigest") != candidate.get("imageId"):
                add(blockers, "positive_verification_digest_mismatch",
                    field + ".verification.positive.verifiedDigest")
            if not safe_text(positive.get("verifier"), SAFE_TEXT, 1, 128):
                add(blockers, "missing_verifier", field + ".verification.positive.verifier")
            if not safe_text(positive.get("policyReference")):
                add(blockers, "missing_verification_policy_reference",
                    field + ".verification.positive.policyReference")
            positive_at = parse_utc(positive.get("verifiedAt"))
            if positive_at is None or (signed_at is not None and positive_at < signed_at) \
                    or (evaluated_at is not None and positive_at > evaluated_at):
                add(blockers, "invalid_positive_verification_time",
                    field + ".verification.positive.verifiedAt")
        negative = verification.get("negative")
        if not isinstance(negative, dict):
            add(blockers, "missing_negative_verification", field + ".verification.negative")
        else:
            if negative.get("expectedFailure") is not True:
                add(blockers, "negative_verification_not_expected_failure",
                    field + ".verification.negative.expectedFailure")
            exit_code = negative.get("exitCode")
            if not integer(exit_code) or exit_code == 0:
                add(blockers, "negative_verification_did_not_fail", field + ".verification.negative.exitCode")
            if not safe_text(negative.get("reason"), SAFE_TEXT, 2, 256):
                add(blockers, "missing_negative_verification_reason",
                    field + ".verification.negative.reason")
            wrong_key = negative.get("wrongKeyId")
            if not safe_text(wrong_key):
                add(blockers, "missing_wrong_key_id", field + ".verification.negative.wrongKeyId")
            elif isinstance(signer, dict) and wrong_key == signer.get("keyId"):
                add(blockers, "negative_verification_used_same_key",
                    field + ".verification.negative.wrongKeyId")
            negative_at = parse_utc(negative.get("verifiedAt"))
            if negative_at is None or (evaluated_at is not None and negative_at > evaluated_at):
                add(blockers, "invalid_negative_verification_time",
                    field + ".verification.negative.verifiedAt")
    approvals = evidence.get("approvals")
    if not isinstance(approvals, list) or len(approvals) > 32:
        add(blockers, "invalid_signing_approvals", field + ".approvals")
    else:
        names = set()
        roles = set()
        for index, approval in enumerate(approvals):
            approval_field = f"{field}.approvals[{index}]"
            if not isinstance(approval, dict) or not safe_person(approval.get("name")) \
                    or not safe_text(approval.get("role")):
                add(blockers, "invalid_signing_approval", approval_field)
                continue
            approved_at = parse_utc(approval.get("approvedAt"))
            if approved_at is None or (evaluated_at is not None and approved_at > evaluated_at):
                add(blockers, "invalid_signing_approval_time", approval_field + ".approvedAt")
            if approval["name"] in names:
                add(blockers, "duplicate_signing_approver", approval_field + ".name")
            names.add(approval["name"])
            roles.add(approval["role"])
        if isinstance(policy, dict) and integer(policy.get("minimumApprovals")) \
                and len(names) < policy["minimumApprovals"]:
            add(blockers, "insufficient_signing_approvals", field + ".approvals")
        if isinstance(policy, dict) and isinstance(policy.get("requiredRoles"), list):
            for role in policy["requiredRoles"]:
                if not isinstance(role, str) or role not in roles:
                    add(blockers, f"missing_signing_approval_role:{role}", field + ".approvals")
    return {
        "status": "FORMAL_SIGNING_VERIFIED" if not blockers else "FORMAL_SIGNING_BLOCKED",
        "signatureReference": evidence.get("signatureReference"),
        "signerKeyId": signer.get("keyId") if isinstance(signer, dict) else None,
        "transparencyMode": transparency.get("mode") if isinstance(transparency, dict) else None,
    }


def verify_reference(base_dir, entry, blockers, field):
    if not isinstance(entry, dict) or not isinstance(entry.get("path"), str) or not entry["path"]:
        add(blockers, "missing_evidence_reference", field)
        return None, None
    path = Path(entry["path"])
    if path.is_absolute():
        add(blockers, "absolute_evidence_path_forbidden", field + ".path")
        return None, None
    loaded = load_json_file(Path(base_dir) / path, blockers, field, require_under=base_dir)
    if loaded is None:
        return None, None
    document, digest = loaded
    declared = entry.get("sha256")
    if not isinstance(declared, str) or not SHA256_HEX.fullmatch(declared):
        add(blockers, "invalid_declared_evidence_hash", field + ".sha256")
    elif declared != digest:
        add(blockers, "evidence_hash_mismatch", field + ".sha256")
    return document, digest


def validate_supply_chain(base_dir, supply_chain, candidate, evaluated_at, blockers):
    result = {"risk": None, "signing": None, "sbom": None, "licenses": None}
    if not isinstance(supply_chain, dict):
        add(blockers, "missing_supply_chain", "supplyChain")
        return result
    sbom_entry = supply_chain.get("sbom")
    sbom, _ = verify_reference(base_dir, sbom_entry, blockers, "supplyChain.sbom")
    if isinstance(sbom, dict):
        if sbom_entry.get("generatedAt") is None:
            add(blockers, "missing_sbom_generated_at", "supplyChain.sbom.generatedAt")
        elif parse_utc(sbom_entry.get("generatedAt")) is None:
            add(blockers, "invalid_sbom_generated_at", "supplyChain.sbom.generatedAt")
        if not integer(sbom_entry.get("components")) or sbom_entry.get("components", 0) <= 0:
            add(blockers, "invalid_sbom_component_count", "supplyChain.sbom.components")
        if sbom_entry.get("unknownLicenses") != 0:
            add(blockers, "sbom_unknown_licenses_present", "supplyChain.sbom.unknownLicenses")
        if sbom_entry.get("reviewItems") != 0:
            add(blockers, "sbom_review_items_present", "supplyChain.sbom.reviewItems")
        bind_candidate(sbom_entry, candidate, blockers, "supplyChain.sbom")
        result["sbom"] = {"sha256": sbom_entry.get("sha256"),
                          "components": sbom_entry.get("components")}
    license_entry = supply_chain.get("licenseInventory")
    license_doc, _ = verify_reference(base_dir, license_entry, blockers, "supplyChain.licenseInventory")
    if isinstance(license_doc, dict):
        if license_entry.get("checked") is not True:
            add(blockers, "license_inventory_not_checked", "supplyChain.licenseInventory.checked")
        if license_entry.get("reviewItems") != 0:
            add(blockers, "license_review_items_present", "supplyChain.licenseInventory.reviewItems")
        if parse_utc(license_entry.get("generatedAt")) is None:
            add(blockers, "invalid_license_generated_at", "supplyChain.licenseInventory.generatedAt")
        bind_candidate(license_entry, candidate, blockers, "supplyChain.licenseInventory")
        result["licenses"] = {"sha256": license_entry.get("sha256")}
    scan_entry = supply_chain.get("vulnerabilities")
    scan, scan_sha = verify_reference(base_dir, scan_entry, blockers, "supplyChain.vulnerabilities")
    policy_entry = supply_chain.get("riskPolicy")
    risk_policy, _ = verify_reference(base_dir, policy_entry, blockers, "supplyChain.riskPolicy")
    acceptance_entry = supply_chain.get("riskAcceptance")
    acceptance, _ = verify_reference(base_dir, acceptance_entry, blockers,
                                     "supplyChain.riskAcceptance")
    if scan is not None:
        result["risk"] = validate_risk_acceptance(scan, acceptance, risk_policy, candidate,
                                                  scan_sha, evaluated_at, blockers)
        if isinstance(acceptance, dict) and isinstance(acceptance.get("approvals"), list):
            approved_ids = {item.get("approvalReference") for item in acceptance["approvals"]
                            if isinstance(item, dict)}
            result["risk"]["acceptedRiskIds"] = sorted(
                item for item in approved_ids if isinstance(item, str))
    signing_policy_entry = supply_chain.get("signingPolicy")
    signing_policy, _ = verify_reference(base_dir, signing_policy_entry, blockers,
                                         "supplyChain.signingPolicy")
    signature_entry = supply_chain.get("signature")
    signature, _ = verify_reference(base_dir, signature_entry, blockers, "supplyChain.signature")
    if signature is not None:
        result["signing"] = validate_signing_evidence(signature, signing_policy, candidate,
                                                      evaluated_at, blockers)
    return result


def validate_bundle(base_dir, bundle):
    blockers = []
    result = {
        "schemaVersion": SCHEMA_VERSION,
        "kind": "rc2_release_gate",
        "productionReleaseAuthorized": False,
        "mergeOrTagPerformed": False,
    }
    if not isinstance(bundle, dict):
        add(blockers, "bundle_not_object", "bundle")
        result["status"] = "RC2_EVIDENCE_GATE_BLOCKED"
        result["blockers"] = blockers
        return result
    if bundle.get("schemaVersion") != SCHEMA_VERSION:
        add(blockers, "unsupported_bundle_schema", "bundle.schemaVersion")
    if bundle.get("classification") != "rc2_target_candidate":
        add(blockers, "bundle_not_rc2_target_candidate", "bundle.classification")
    if bundle.get("productionReleaseAuthorized") is True:
        add(blockers, "evidence_must_not_claim_release_authority", "bundle.productionReleaseAuthorized")
    candidate = bundle.get("candidate")
    validate_candidate(candidate, blockers)
    evaluated_at = parse_utc(bundle.get("evaluatedAt"))
    if evaluated_at is None:
        add(blockers, "invalid_evaluated_at", "bundle.evaluatedAt")
    entries = bundle.get("reports")
    phases_seen = {}
    report_results = []
    if not isinstance(entries, list) or len(entries) > 32:
        add(blockers, "missing_report_entries", "bundle.reports")
        entries = []
    for index, entry in enumerate(entries):
        field = f"bundle.reports[{index}]"
        if not isinstance(entry, dict):
            add(blockers, "invalid_report_entry", field)
            continue
        phase = entry.get("phase")
        if phase not in PHASES:
            add(blockers, "unknown_report_phase", field + ".phase")
            continue
        if phase in phases_seen:
            add(blockers, f"duplicate_phase:{phase}", field + ".phase")
            continue
        phases_seen[phase] = index
        report, _ = verify_reference(base_dir, entry, blockers, f"reports.{phase}")
        if report is None:
            continue
        summary = validate_report(report, phase, candidate, blockers)
        if summary is not None:
            summary["reportSha256"] = entry.get("sha256")
            report_results.append(summary)
    for phase in PHASES:
        if phase not in phases_seen:
            add(blockers, f"missing_phase:{phase}", f"bundle.reports.{phase}")
    supply_results = validate_supply_chain(base_dir, bundle.get("supplyChain"), candidate,
                                           evaluated_at, blockers)
    accepted_risk_ids = set()
    if isinstance(supply_results.get("risk"), dict):
        accepted_risk_ids = set(supply_results["risk"].get("acceptedRiskIds") or [])
    for summary in report_results:
        for reference in summary.get("acceptedRiskReferences", []):
            if reference not in accepted_risk_ids:
                add(blockers, "report_acceptance_reference_unknown",
                    f"reports.{summary['phase']}.risks.{reference}")
    authorization = bundle.get("releaseAuthorization")
    if authorization is not None and not isinstance(authorization, dict):
        add(blockers, "invalid_release_authorization", "bundle.releaseAuthorization")
    elif isinstance(authorization, dict) and authorization.get("granted") is True:
        for key in ("reference", "authorizedBy", "authorizedAt"):
            if key == "authorizedAt":
                if parse_utc(authorization.get(key)) is None:
                    add(blockers, "invalid_release_authorization", "bundle.releaseAuthorization." + key)
            elif not safe_text(authorization.get(key)):
                add(blockers, "invalid_release_authorization", "bundle.releaseAuthorization." + key)
    passed = not blockers
    result.update({
        "status": "RC2_EVIDENCE_GATE_PASSED" if passed else "RC2_EVIDENCE_GATE_BLOCKED",
        "evaluatedAt": bundle.get("evaluatedAt"),
        "candidate": {
            "revision": candidate.get("revision") if isinstance(candidate, dict) else None,
            "imageId": candidate.get("imageId") if isinstance(candidate, dict) else None,
            "jarSha256": candidate.get("jarSha256") if isinstance(candidate, dict) else None,
            "configVersion": candidate.get("configVersion") if isinstance(candidate, dict) else None,
        },
        "phases": sorted(report_results, key=lambda item: item["phase"]),
        "phaseCount": len(phases_seen),
        "supplyChain": supply_results,
        "blockers": blockers,
        "conclusion": (
            "All P1 to P8 reports share one candidate, JAR, OCI digest and config, and supply-chain "
            "evidence is consistent. Named owner sign-off and explicit release authorization remain "
            "separate; this gate does not merge, tag, publish or authorize release."
            if passed else
            "Evidence is incomplete or conflicting. Do not merge main, create a release tag or publish."
        ),
    })
    if isinstance(authorization, dict):
        result["releaseAuthorizationObserved"] = {
            "granted": authorization.get("granted") is True,
            "reference": authorization.get("reference"),
            "authorizedBy": authorization.get("authorizedBy"),
            "authorizedAt": authorization.get("authorizedAt"),
        }
    return result


def write_json(path, payload):
    path.write_text(json.dumps(payload, ensure_ascii=False, indent=2, allow_nan=False) + "\n",
                    encoding="utf-8")


def prepare_output_dir(path):
    if path.exists():
        raise ValueError("output_directory_must_be_new")
    path.mkdir(mode=0o700, parents=True)


def render_gate_markdown(report):
    lines = ["# RC2 统一验收门禁报告", "",
             f"结论：`{report['status']}`。本报告不授予生产发布权，不执行合并、标签或发布。", "",
             f"- 评估时间：`{report.get('evaluatedAt')}`",
             f"- 候选提交：`{report.get('candidate', {}).get('revision')}`",
             f"- 镜像摘要：`{report.get('candidate', {}).get('imageId')}`",
             f"- JAR SHA-256：`{report.get('candidate', {}).get('jarSha256')}`",
             f"- 配置版本：`{report.get('candidate', {}).get('configVersion')}`",
             f"- 已绑定阶段：{report.get('phaseCount', 0)}/8"]
    phases = report.get("phases") or []
    if phases:
        lines += ["", "## P1 至 P8 证据", "",
                  "| 阶段 | 负责人 | 复核人 | 结论 | 检查数 | 报告 SHA-256 |",
                  "|---|---|---|---|---:|---|"]
        for phase in phases:
            lines += [f"| {phase['phase']} | {phase.get('owner')} | {phase.get('reviewer')} | "
                      f"{phase.get('conclusion')} | {phase.get('checkCount')} | "
                      f"`{phase.get('reportSha256')}` |"]
    supply = report.get("supplyChain") or {}
    risk = supply.get("risk") or {}
    signing = supply.get("signing") or {}
    lines += ["", "## 供应链与签名", "",
              f"- SBOM 组件：{(supply.get('sbom') or {}).get('components', '未验证')}",
              f"- 残留风险：`{risk.get('status', '未验证')}`",
              f"- 正式签名：`{signing.get('status', '未验证')}`"]
    if report.get("blockers"):
        lines += ["", "## 阻断项", ""]
        lines += [f"- `{item['code']}`（`{item['field']}`）" for item in report["blockers"]]
    lines += ["", "## 结论说明", "", report.get("conclusion", "")]
    return "\n".join(lines) + "\n"


def render_risk_markdown(report):
    lines = ["# 残留漏洞风险验收报告", "",
             f"结论：`{report['status']}`。本报告不授予生产发布权。", "",
             f"- 扫描 SHA-256：`{report.get('scanSha256')}`",
             f"- 已接受发现数：{report.get('risk', {}).get('acceptedFindings', 0)}"]
    if report.get("blockers"):
        lines += ["", "## 阻断项", ""]
        lines += [f"- `{item['code']}`（`{item['field']}`）" for item in report["blockers"]]
    return "\n".join(lines) + "\n"


def render_signing_markdown(report):
    lines = ["# 正式签名验证报告", "",
             f"结论：`{report['status']}`。本报告不授予生产发布权。", "",
             f"- 签名引用：`{report.get('signing', {}).get('signatureReference')}`",
             f"- 签名密钥：`{report.get('signing', {}).get('signerKeyId')}`",
             f"- 透明度模式：`{report.get('signing', {}).get('transparencyMode')}`"]
    if report.get("blockers"):
        lines += ["", "## 阻断项", ""]
        lines += [f"- `{item['code']}`（`{item['field']}`）" for item in report["blockers"]]
    return "\n".join(lines) + "\n"


def gate_command(args):
    prepare_output_dir(args.output_dir)
    blockers = []
    loaded = load_json_file(args.bundle, blockers, "bundle")
    if loaded is None:
        report = {
            "schemaVersion": SCHEMA_VERSION, "kind": "rc2_release_gate",
            "status": "RC2_EVIDENCE_GATE_BLOCKED", "productionReleaseAuthorized": False,
            "mergeOrTagPerformed": False, "blockers": blockers,
        }
    else:
        bundle, _ = loaded
        report = validate_bundle(args.bundle.parent, bundle)
    write_json(args.output_dir / "rc2-gate-report.json", report)
    (args.output_dir / "rc2-gate-report.md").write_text(render_gate_markdown(report), encoding="utf-8")
    print(report["status"])
    return 0 if report["status"] == "RC2_EVIDENCE_GATE_PASSED" else 2


def risks_command(args):
    prepare_output_dir(args.output_dir)
    blockers = []
    loaded = load_json_file(args.scan, blockers, "vulnerabilities")
    policy_loaded = load_json_file(args.policy, blockers, "riskPolicy")
    acceptance_loaded = load_json_file(args.acceptance, blockers, "riskAcceptance")
    evaluated_at = parse_utc(args.evaluated_at) if args.evaluated_at else utc_now()
    if args.evaluated_at and evaluated_at is None:
        add(blockers, "invalid_evaluated_at", "evaluatedAt")
    if loaded is None or policy_loaded is None or acceptance_loaded is None:
        result = {"status": "RESIDUAL_RISK_BLOCKED"}
    else:
        scan, scan_sha = loaded
        policy, _ = policy_loaded
        acceptance, _ = acceptance_loaded
        candidate = scan
        if args.candidate:
            candidate_loaded = load_json_file(args.candidate, blockers, "candidate")
            candidate = candidate_loaded[0] if candidate_loaded is not None else {}
        risk_blockers = []
        result = validate_risk_acceptance(scan, acceptance, policy, candidate, scan_sha,
                                          evaluated_at, risk_blockers)
        blockers.extend(risk_blockers)
        result["scanSha256"] = scan_sha
    report = {
        "schemaVersion": SCHEMA_VERSION, "kind": "residual_vulnerability_risk",
        "status": "RESIDUAL_RISK_ACCEPTED" if not blockers else "RESIDUAL_RISK_BLOCKED",
        "productionReleaseAuthorized": False, "blockers": blockers,
        "risk": result,
    }
    write_json(args.output_dir / "risk-report.json", report)
    (args.output_dir / "risk-report.md").write_text(render_risk_markdown(report), encoding="utf-8")
    print(report["status"])
    return 0 if report["status"] == "RESIDUAL_RISK_ACCEPTED" else 2


def signing_command(args):
    prepare_output_dir(args.output_dir)
    blockers = []
    evidence_loaded = load_json_file(args.evidence, blockers, "signature")
    policy_loaded = load_json_file(args.policy, blockers, "signingPolicy")
    candidate_loaded = load_json_file(args.candidate, blockers, "candidate")
    evaluated_at = parse_utc(args.evaluated_at) if args.evaluated_at else utc_now()
    if args.evaluated_at and evaluated_at is None:
        add(blockers, "invalid_evaluated_at", "evaluatedAt")
    if evidence_loaded is None or policy_loaded is None or candidate_loaded is None:
        result = {"status": "FORMAL_SIGNING_BLOCKED"}
    else:
        result = validate_signing_evidence(evidence_loaded[0], policy_loaded[0],
                                           candidate_loaded[0], evaluated_at, blockers)
    report = {
        "schemaVersion": SCHEMA_VERSION, "kind": "formal_signing_verification",
        "status": "FORMAL_SIGNING_VERIFIED" if not blockers else "FORMAL_SIGNING_BLOCKED",
        "productionReleaseAuthorized": False, "blockers": blockers, "signing": result,
    }
    write_json(args.output_dir / "signing-report.json", report)
    (args.output_dir / "signing-report.md").write_text(render_signing_markdown(report),
                                                       encoding="utf-8")
    print(report["status"])
    return 0 if report["status"] == "FORMAL_SIGNING_VERIFIED" else 2


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    subparsers = parser.add_subparsers(dest="command", required=True)
    gate = subparsers.add_parser("gate", help="aggregate unified RC2 evidence")
    gate.add_argument("--bundle", type=Path, required=True)
    gate.add_argument("--output-dir", type=Path, required=True)
    gate.set_defaults(handler=gate_command)
    risks = subparsers.add_parser("risks", help="verify residual vulnerability risk acceptance")
    risks.add_argument("--scan", type=Path, required=True)
    risks.add_argument("--policy", type=Path, required=True)
    risks.add_argument("--acceptance", type=Path, required=True)
    risks.add_argument("--candidate", type=Path)
    risks.add_argument("--evaluated-at")
    risks.add_argument("--output-dir", type=Path, required=True)
    risks.set_defaults(handler=risks_command)
    signing = subparsers.add_parser("signing", help="verify formal signing evidence")
    signing.add_argument("--evidence", type=Path, required=True)
    signing.add_argument("--policy", type=Path, required=True)
    signing.add_argument("--candidate", type=Path, required=True)
    signing.add_argument("--evaluated-at")
    signing.add_argument("--output-dir", type=Path, required=True)
    signing.set_defaults(handler=signing_command)
    args = parser.parse_args(argv)
    try:
        return args.handler(args)
    except ValueError as error:
        print(str(error), file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
