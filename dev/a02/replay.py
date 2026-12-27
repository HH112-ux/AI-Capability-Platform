"""Run from any directory with Python 3.10+, Maven 3.10.3 (offline cache), JDK 25."""

import json
from collections import Counter, defaultdict
from pathlib import Path
import subprocess
import sys
import tempfile

sys.dont_write_bytecode = True
from corpus import CONTROL, MODEL, PROMPT_REVISION, REVISION, copy_cases, profile_cases


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
BUILD = ROOT / "target/a02"
OUTPUT_CODES = {
    "equalsTextLength": "LENGTH_MISMATCH", "minCharacters": "TOO_SHORT", "maxCharacters": "TOO_LONG",
    "forbiddenTerms": "FORBIDDEN_TERM", "requiredTerms": "MISSING_TERM", "itemCount": "CANDIDATE_COUNT",
    "maxLength": "SCHEMA_INVALID", "maximum": "SCHEMA_INVALID", "minItems": "SCHEMA_INVALID",
    "baseline_forbidden_terms": "FORBIDDEN_TERM", "price": "FORBIDDEN_TERM", "required": "MISSING_FIELD",
}
CHECKS = ("selfCount", "range", "required", "forbidden", "nearTarget")


def verify(sample, row):
    id_ = sample["caseId"]
    if row["caseId"] != id_ or row["result"] != sample["expected"]:
        raise ValueError((id_, sample["expected"], row))
    details = row["diagnostics"]
    observed = Counter(f"{d['field']}/{d['rule']}" for d in details)
    if observed != Counter(sample["diagnostics"]):
        raise ValueError((id_, sample["diagnostics"], details))
    if row["result"] == "OUTPUT_INVALID":
        for detail in details:
            if OUTPUT_CODES[detail["rule"]] != detail["code"]:
                raise ValueError((id_, detail))
    if "candidates" in row:
        for item, fixed in zip(row["candidates"], sample["fixedResponse"]["candidates"], strict=True):
            if (item["declared"], item["actual"]) != (fixed["length"], len(fixed["text"])):
                raise ValueError((id_, item))
    row["diagnostics"] = sorted(({k: d[k] for k in ("field", "code", "rule") if k in d}
                                 for d in details), key=lambda d: (d["field"], d["rule"]))
    row.update(group=sample["group"], corpusRevision=REVISION,
               outputAvailable=row["result"] == "COMPLETE", twoUsableDistinct=sample["twoUsableDistinct"])
    return row


def show_totals(rows):
    groups = defaultdict(list)
    for row in rows:
        groups[row["group"]].append(row)
    for group, cases in groups.items():
        candidates = [item for row in cases for item in row.get("candidates", [])]
        passes = {key: sum(item[key] for item in candidates) for key in CHECKS}
        codes = Counter(d.get("code", d["rule"]) for row in cases if row["result"] == "OUTPUT_INVALID"
                        for d in row["diagnostics"])
        print(group, len(cases), dict(Counter(row["result"] for row in cases)), dict(codes),
              f"candidates={len(candidates)}", passes)


def main():
    BUILD.mkdir(parents=True, exist_ok=True)
    cases = [*copy_cases(), *profile_cases()]
    if len({c["caseId"] for c in cases}) != len(cases):
        raise ValueError("duplicate caseId")
    corpus = dict(revision=REVISION, model=MODEL, promptRevision=PROMPT_REVISION, controlPrompt=CONTROL, cases=cases)
    with tempfile.TemporaryDirectory(dir=BUILD) as scratch:
        project = Path(scratch)
        fixtures = project / "cases.json"
        fixtures.write_text(json.dumps(corpus, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        subprocess.run([ROOT / "mvnw", "-o", "-B", "-ntp", "-Dtest=A02Replay", f"-Da02.dir={project}", "test"],
                       cwd=ROOT, check=True)
        observed = json.loads((project / "observed.json").read_text(encoding="utf-8"))
        rows = [verify(case, row) for case, row in zip(cases, observed, strict=True)]
        evidence = project / "observed.jsonl"
        evidence.write_text("".join(json.dumps(row, ensure_ascii=False, separators=(",", ":")) + "\n"
                                    for row in rows), encoding="utf-8")
        fixtures.replace(BUILD / "cases.json")
        evidence.replace(BUILD / "observed.jsonl")
    show_totals(rows)
    print("Verified", len(rows), "cases in", BUILD)


if __name__ == "__main__":
    main()
