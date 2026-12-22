"""Check paired evaluation scope, return aggregate metrics only."""
import json
import sys
from pathlib import Path
from math import isfinite


def compare(cloud, local):
    results = {}
    baseline = None
    for provider, report in (("deepseek", cloud), ("ollama", local)):
        target, corpus, retrieval = report["target"], report["corpus"], report["retrieval"]
        answers, runs = report["answers"], report["capabilities"]
        if (target["provider"] != provider or report["classification"] != "target"
                or report["evidenceStatus"] != "AUTOMATED_TARGET_GATE_PASSED" or report["gateBlockers"]
                or report["billingReconciliation"]["reconciled"] is not True
                or report["billingReconciliation"]["amountMismatches"] != 0 or not retrieval["complete"]
                or not answers["indexStable"] or answers["indexRevisions"] != retrieval["indexRevisions"]
                or report["source"]["dirty"] is not False or not report["source"]["commit"]):
            raise ValueError("Incomplete acceptance evidence")
        scope = (report["source"]["commit"], corpus["sha256"], corpus["sampleCounts"], target["application"],
                 retrieval["topK"], retrieval["embeddingModels"], retrieval["indexRevisions"])
        if baseline is not None and scope != baseline:
            raise ValueError("Different evaluation scopes")
        baseline = scope
        metrics = {"hybridRecall": retrieval["hybrid"]["recallAtK"], "hybridMrr": retrieval["hybrid"]["mrrAtK"],
                   "citationPrecision": answers["citationPrecision"], "refusalAccuracy": answers["refusalAccuracy"],
                   "fieldAccuracy": runs["fieldAccuracy"], "evidenceCompleteness": runs["evidenceCompleteness"],
                   "p95Millis": runs["p95Millis"], "ledgerMicrounits": report["billingReconciliation"]["ledgerCostMicrounits"]}
        if any(type(v) not in (int, float) or not isfinite(v) or v < 0 for v in metrics.values()):
            raise ValueError("Missing measurement")
        metrics["currencies"] = report["billingReconciliation"]["currencies"]
        results[provider] = metrics
    return {"metrics": results, "productionReleaseAuthorized": False}


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("Expected DeepSeek and Ollama report paths")
    try:
        print(json.dumps(compare(*(json.loads(Path(path).read_text()) for path in sys.argv[1:])), indent=2))
    except (ValueError, KeyError, TypeError, OSError):
        raise SystemExit("Pair blocked. Check coverage, accounting and comparison scope.")
