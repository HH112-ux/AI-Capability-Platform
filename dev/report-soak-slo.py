#!/usr/bin/env python3
"""Generate a fail-closed SLO report from a stability report and explicit policy."""
from __future__ import annotations

import argparse
import datetime
import hashlib
import json
import math
from pathlib import Path
import re
import sys

OPERATORS = {
    "lte": lambda observed, target: observed <= target,
    "lt": lambda observed, target: observed < target,
    "gte": lambda observed, target: observed >= target,
    "gt": lambda observed, target: observed > target,
    "eq": lambda observed, target: observed == target,
}
PATH_SEGMENT = re.compile(r"([A-Za-z][A-Za-z0-9_]*)(?:\[([0-9]{1,3})\])?")
SAFE_LABEL = re.compile(r"[A-Za-z0-9_.:/@+-]{1,128}")


class PolicyError(ValueError):
    pass


def read_json(path: Path):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, UnicodeError, json.JSONDecodeError) as error:
        raise PolicyError("input_json_unreadable") from error


def parse_path(path: str):
    if not isinstance(path, str) or not path or len(path) > 256:
        raise PolicyError("invalid_metric_path")
    segments = []
    for part in path.split("."):
        match = PATH_SEGMENT.fullmatch(part)
        if not match:
            raise PolicyError("invalid_metric_path")
        segments.append((match[1], int(match[2]) if match[2] is not None else None))
    return segments


def lookup(value, path: str):
    current = value
    for name, index in parse_path(path):
        if not isinstance(current, dict) or name not in current:
            return None
        current = current[name]
        if index is not None:
            if not isinstance(current, list) or index >= len(current):
                return None
            current = current[index]
    return current


def finite_number(value):
    return (isinstance(value, (int, float)) and not isinstance(value, bool)
            and math.isfinite(value))


def parse_utc(value):
    if not isinstance(value, str):
        return None
    try:
        parsed = datetime.datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        return None
    if parsed.tzinfo is None or parsed.utcoffset() != datetime.timedelta(0):
        return None
    return parsed


def validate_policy(policy):
    if not isinstance(policy, dict) or policy.get("schemaVersion") != 1:
        raise PolicyError("unsupported_policy")
    if policy.get("classification") not in ("local_synthetic", "target_environment"):
        raise PolicyError("invalid_policy_classification")
    for key in ("allowLocalSynthetic", "requirePrometheusSnapshots"):
        if not isinstance(policy.get(key), bool):
            raise PolicyError("invalid_policy_boolean")
    stages = policy.get("minimumStages")
    if not isinstance(stages, int) or isinstance(stages, bool) or not (1 <= stages <= 12):
        raise PolicyError("invalid_minimum_stages")
    required_metadata = policy.get("requiredMetadata", [])
    allowed_metadata = {"revision", "imageId", "environmentLabel", "configVersion",
                        "startedAt", "finishedAt"}
    if (not isinstance(required_metadata, list)
            or not set(required_metadata).issubset(allowed_metadata)):
        raise PolicyError("invalid_required_metadata")
    thresholds = policy.get("thresholds")
    if not isinstance(thresholds, dict) or not thresholds:
        raise PolicyError("missing_thresholds")
    for path, rule in thresholds.items():
        parse_path(path)
        if (not isinstance(rule, dict) or rule.get("operator") not in OPERATORS
                or not finite_number(rule.get("value"))):
            raise PolicyError("invalid_threshold")
    denominators = policy.get("denominators", [])
    if not isinstance(denominators, list):
        raise PolicyError("invalid_denominators")
    for rule in denominators:
        if (not isinstance(rule, dict) or not isinstance(rule.get("path"), str)
                or rule.get("operator", "gte") not in OPERATORS
                or not finite_number(rule.get("value", 1))):
            raise PolicyError("invalid_denominator")
        parse_path(rule["path"])


def safe_text(value, minimum=1, maximum=128):
    return (isinstance(value, str) and minimum <= len(value) <= maximum
            and bool(SAFE_LABEL.fullmatch(value)))


def safe_person(value):
    return (isinstance(value, str) and 1 <= len(value) <= 128
            and value == value.strip() and value.isprintable()
            and "`" not in value and "<" not in value and ">" not in value)


def evaluate(report, policy, owner=None, reviewer=None):
    validate_policy(policy)
    blockers = []
    target = policy["classification"] == "target_environment"
    if report.get("classification") != policy["classification"]:
        if not (policy["allowLocalSynthetic"]
                and report.get("classification") == "local_synthetic"):
            blockers.append("classification_mismatch")
    if report.get("result") != "PASS":
        blockers.append("stability_result_not_pass")
    if target:
        revision = report.get("revision")
        if not isinstance(revision, str) or not re.fullmatch(r"[0-9a-f]{40}", revision):
            blockers.append("invalid_revision")
        image = report.get("imageId")
        if not isinstance(image, str) or not re.fullmatch(r"sha256:[0-9a-f]{64}", image):
            blockers.append("invalid_image_digest")
        started = parse_utc(report.get("startedAt"))
        finished = parse_utc(report.get("finishedAt"))
        if started is None or finished is None or finished < started:
            blockers.append("invalid_utc_timestamps")
        if not safe_person(owner) or not safe_person(reviewer):
            blockers.append("missing_owner_or_reviewer")
    for field in policy.get("requiredMetadata", []):
        value = report.get(field)
        if field in ("revision", "imageId", "startedAt", "finishedAt"):
            continue
        if not safe_text(value):
            blockers.append("missing_metadata_" + field)
    if policy["requirePrometheusSnapshots"]:
        snapshots = report.get("prometheusSnapshots")
        samples = snapshots.get("samples") if isinstance(snapshots, dict) else None
        values = snapshots.get("values") if isinstance(snapshots, dict) else None
        if (not isinstance(samples, int) or isinstance(samples, bool) or samples < 1
                or not isinstance(values, list) or len(values) != samples):
            blockers.append("missing_or_incomplete_prometheus_snapshots")
        elif any(parse_utc(sample.get("observedAt")) is None
                 or not isinstance(sample.get("values"), dict) for sample in values):
            blockers.append("invalid_prometheus_snapshot")
    stages = report.get("stages")
    if not isinstance(stages, list) or len(stages) < policy["minimumStages"]:
        blockers.append("insufficient_load_stages")
    else:
        for stage in stages:
            if (not isinstance(stage, dict) or not isinstance(stage.get("clients"), int)
                    or stage.get("clients", 0) < 1 or not isinstance(stage.get("seconds"), int)
                    or stage.get("seconds", 0) < 5):
                blockers.append("invalid_stage_denominator")
                break
    denominator_results = []
    for rule in policy.get("denominators", []):
        observed = lookup(report, rule["path"])
        operator = rule.get("operator", "gte")
        threshold = rule.get("value", 1)
        passed = finite_number(observed) and OPERATORS[operator](observed, threshold)
        denominator_results.append({"path": rule["path"], "observed": observed,
                                    "operator": operator, "threshold": threshold, "passed": passed})
        if not passed:
            blockers.append("denominator_failed:" + rule["path"])
    threshold_results = []
    for path, rule in policy["thresholds"].items():
        observed = lookup(report, path)
        passed = finite_number(observed) and OPERATORS[rule["operator"]](observed, rule["value"])
        threshold_results.append({"path": path, "observed": observed, "operator": rule["operator"],
                                  "threshold": rule["value"], "passed": bool(passed)})
        if not passed:
            blockers.append("threshold_failed:" + path)
    if report.get("classification") == "local_synthetic" and not target:
        status = "LOCAL_SLO_REFERENCE_PASSED" if not blockers else "SLO_GATE_BLOCKED"
    else:
        status = "AUTOMATED_TARGET_SLO_GATE_PASSED" if not blockers else "SLO_GATE_BLOCKED"
    if report.get("classification") == "local_synthetic" and target:
        status = "SLO_GATE_BLOCKED"
    return {
        "schemaVersion": 1,
        "productionReleaseAuthorized": False,
        "status": status,
        "sourceClassification": report.get("classification"),
        "policyClassification": policy["classification"],
        "owner": owner if safe_person(owner) else None,
        "reviewer": reviewer if safe_person(reviewer) else None,
        "reportSha256": None,
        "policySha256": None,
        "thresholds": threshold_results,
        "denominators": denominator_results,
        "blockers": blockers,
    }


def sha256_file(path: Path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def render_markdown(result):
    lines = ["# SLO 自动门禁报告", "",
             f"结论：`{result['status']}`。本报告不授予生产发布权。", "",
             f"- 来源分类：`{result['sourceClassification']}`",
             f"- 策略分类：`{result['policyClassification']}`",
             f"- 原始报告 SHA-256：`{result['reportSha256']}`",
             f"- 策略文件 SHA-256：`{result['policySha256']}`"]
    if result["owner"] or result["reviewer"]:
        lines += [f"- 负责人：`{result['owner'] or 'missing'}`",
                  f"- 复核人：`{result['reviewer'] or 'missing'}`"]
    lines += ["", "## 阈值", "", "| 指标 | 实测 | 规则 | 门槛 | 结果 |", "|---|---:|---|---:|---|"]
    for row in result["thresholds"]:
        observed = "—" if row["observed"] is None else row["observed"]
        lines += [f"| `{row['path']}` | {observed} | {row['operator']} | "
                  f"{row['threshold']} | {'PASS' if row['passed'] else 'FAIL'} |"]
    if result["denominators"]:
        lines += ["", "## 分母", "", "| 路径 | 实测 | 规则 | 门槛 | 结果 |", "|---|---:|---|---:|---|"]
        for row in result["denominators"]:
            observed = "—" if row["observed"] is None else row["observed"]
            lines += [f"| `{row['path']}` | {observed} | {row['operator']} | "
                      f"{row['threshold']} | {'PASS' if row['passed'] else 'FAIL'} |"]
    if result["blockers"]:
        lines += ["", "## 阻断项", ""] + [f"- `{blocker}`" for blocker in result["blockers"]]
    return "\n".join(lines) + "\n"


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--report", type=Path, required=True)
    parser.add_argument("--policy", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--owner")
    parser.add_argument("--reviewer")
    args = parser.parse_args(argv)
    if args.output_dir.exists():
        parser.error("choose a fresh output directory")
    try:
        report = read_json(args.report)
        policy = read_json(args.policy)
        if not isinstance(report, dict):
            raise PolicyError("invalid_report")
        result = evaluate(report, policy, args.owner, args.reviewer)
    except PolicyError as error:
        print(str(error), file=sys.stderr)
        return 2
    result["reportSha256"] = sha256_file(args.report)
    result["policySha256"] = sha256_file(args.policy)
    args.output_dir.mkdir(mode=0o700, parents=True)
    (args.output_dir / "slo-report.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    (args.output_dir / "slo-report.md").write_text(render_markdown(result), encoding="utf-8")
    print(result["status"])
    return 0 if result["status"].endswith("PASSED") else 2


if __name__ == "__main__":
    sys.exit(main())
