#!/usr/bin/env python3
"""Evaluate retrieval, cited answers, model capabilities and optional provider billing.

The script never writes prompts, questions, documents, answers or credentials into
its reports. A corpus must declare whether it is smoke, synthetic or target data;
only a target corpus with provenance, thresholds and complete accounting can pass
the automated target gate. Passing that gate never authorizes a production release.
"""

from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import math
import os
import re
import secrets
import subprocess
import sys
import time
import urllib.error
import urllib.request
import urllib.parse
import stat
import uuid
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
TERMINAL_RUN_STATUSES = {"SUCCEEDED", "FAILED", "TIMED_OUT", "CANCELLED"}
COMPARATORS = {"gte", "gt", "lte", "lt", "eq"}
CLASSIFICATIONS = {"smoke", "synthetic", "target"}


class EvaluationError(RuntimeError):
    """A safe, user-facing validation or execution failure."""


class ApiCallError(EvaluationError):
    def __init__(self, status: int | None, code: str, method: str, path: str):
        self.status = status
        self.code = code
        self.method = method
        self.path = path
        label = str(status) if status is not None else "network"
        super().__init__(f"{method} {path} failed ({label}, {code})")


def utc_now() -> str:
    return dt.datetime.now(dt.timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


def percentile(values: list[float], fraction: float) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    rank = max(1, math.ceil(len(ordered) * fraction))
    return round(ordered[rank - 1], 3)


def latency_summary(values: list[float]) -> dict[str, Any]:
    return {
        "sampleCount": len(values),
        "p50Millis": percentile(values, 0.50),
        "p95Millis": percentile(values, 0.95),
        "p99Millis": percentile(values, 0.99),
    }


def ratio(numerator: int | float, denominator: int | float) -> float | None:
    if denominator == 0:
        return None
    return round(numerator / denominator, 6)


def read_token(path: str | None) -> str | None:
    if not path:
        return None
    try:
        with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as handle:
            info = os.fstat(handle.fileno())
            if not stat.S_ISREG(info.st_mode) or info.st_mode & 0o077 or info.st_size > 65536:
                raise EvaluationError("Use a private regular token file (0600 or 0400).")
            token = handle.read(65537).decode("ascii").strip()
    except (OSError, UnicodeError) as error:
        raise EvaluationError("The authorization token file could not be read.") from error
    if not re.fullmatch(r"[!-~]{1,65536}", token):
        raise EvaluationError("The authorization token file must contain one token without line breaks.")
    return token


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def checked_base(url):
    try:
        parts = urllib.parse.urlsplit(url)
        if (parts.hostname and parts.username is None and not parts.query and not parts.fragment
                and parts.port != 0 and (parts.scheme == "https" or
                (parts.scheme == "http" and parts.hostname in {"127.0.0.1", "::1"}))):
            return url.rstrip("/")
    except ValueError:
        pass
    raise EvaluationError("Use HTTPS or a numeric loopback HTTP endpoint without credentials.")


def api_request(base_url: str, path: str, token: str | None, *, method: str = "GET",
                body: Any = None, timeout: float = 60,
                extra_headers: dict[str, str] | None = None) -> tuple[int, Any]:
    headers = {"Accept": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = None
    if body is not None:
        data = json.dumps(body, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        headers["Content-Type"] = "application/json"
    if extra_headers:
        headers.update(extra_headers)
    request = urllib.request.Request(checked_base(base_url) + path, data=data, headers=headers, method=method)
    try:
        response = urllib.request.build_opener(NoRedirect()).open(request, timeout=timeout)
    except urllib.error.HTTPError as error:
        code = "HTTP_ERROR"
        try:
            payload = json.loads(error.read(65_536))
            if isinstance(payload, dict) and isinstance(payload.get("code"), str):
                candidate = payload["code"][:80]
                if re.fullmatch(r"[A-Z][A-Z0-9_]{0,79}", candidate):
                    code = candidate
        except (ValueError, OSError):
            pass
        finally:
            error.close()
        raise ApiCallError(error.code, code, method, path) from None
    except (urllib.error.URLError, TimeoutError, OSError):
        raise ApiCallError(None, "NETWORK_ERROR", method, path) from None
    with response:
        raw = response.read()
        if not raw:
            return response.status, {}
        try:
            return response.status, json.loads(raw)
        except (ValueError, UnicodeDecodeError):
            raise ApiCallError(response.status, "INVALID_JSON", method, path) from None


def load_corpus(path: str) -> tuple[dict[str, Any], str]:
    try:
        raw = Path(path).read_bytes()
    except OSError as error:
        raise EvaluationError("The evaluation corpus could not be read.") from error
    digest = hashlib.sha256(raw).hexdigest()
    try:
        decoded = json.loads(raw)
    except (ValueError, UnicodeDecodeError):
        decoded = None
    if isinstance(decoded, dict):
        corpus = decoded
    else:
        corpus = load_jsonl_corpus(raw)
    normalize_corpus(corpus)
    return corpus, digest


def load_jsonl_corpus(raw: bytes) -> dict[str, Any]:
    metadata: dict[str, Any] = {}
    samples: dict[str, list[dict[str, Any]]] = {
        "retrieval": [], "answers": [], "capabilities": [],
    }
    try:
        lines = raw.decode("utf-8").splitlines()
    except UnicodeDecodeError as error:
        raise EvaluationError("The evaluation corpus is not valid UTF-8.") from error
    for number, line in enumerate(lines, start=1):
        if not line.strip():
            continue
        try:
            record = json.loads(line)
        except ValueError as error:
            raise EvaluationError(f"Invalid JSONL corpus record at line {number}.") from error
        if not isinstance(record, dict):
            raise EvaluationError(f"JSONL corpus record at line {number} must be an object.")
        kind = record.get("type")
        if number == 1 and kind in {"metadata", "corpus"}:
            metadata = {key: value for key, value in record.items() if key != "type"}
            continue
        target = {"retrieval": "retrieval", "answer": "answers", "answers": "answers",
                  "capability": "capabilities", "capabilities": "capabilities"}.get(kind)
        if target is None:
            raise EvaluationError(f"Unsupported JSONL corpus record type at line {number}.")
        samples[target].append({key: value for key, value in record.items() if key != "type"})
    if not metadata:
        raise EvaluationError("A JSONL corpus must start with a metadata record.")
    return {**metadata, **samples}


def normalize_corpus(corpus: dict[str, Any]) -> None:
    if corpus.get("schemaVersion", 1) != 1:
        raise EvaluationError("Only evaluation corpus schemaVersion 1 is supported.")
    if not isinstance(corpus.get("name"), str) or not corpus["name"].strip():
        raise EvaluationError("The evaluation corpus requires a non-blank name.")
    if not isinstance(corpus.get("version"), (str, int)) or not str(corpus["version"]).strip():
        raise EvaluationError("The evaluation corpus requires a version.")
    corpus["name"] = " ".join(corpus["name"].split())[:200]
    corpus["version"] = " ".join(str(corpus["version"]).split())[:80]
    if corpus.get("classification") not in CLASSIFICATIONS:
        raise EvaluationError("Corpus classification must be smoke, synthetic or target.")
    provenance = corpus.get("provenance")
    if provenance is not None:
        if not isinstance(provenance, dict):
            raise EvaluationError("Corpus provenance must be an object.")
        if corpus["classification"] == "target":
            require_text(provenance.get("source"), "Target provenance requires a source.")
            require_text(provenance.get("owner"), "Target provenance requires an owner.")
    for section in ("retrieval", "answers", "capabilities"):
        value = corpus.get(section, [])
        if not isinstance(value, list) or any(not isinstance(item, dict) for item in value):
            raise EvaluationError(f"Corpus section {section} must be a list of objects.")
        corpus[section] = value
    for sample in corpus["retrieval"]:
        require_text(sample.get("query"), "Each retrieval sample requires a query.")
        validate_source_keys(sample.get("expectedSourceKeys"), "retrieval")
        if "topK" in sample and (not isinstance(sample["topK"], int)
                                 or sample["topK"] < 1 or sample["topK"] > 50):
            raise EvaluationError("Retrieval sample topK must be between 1 and 50.")
    for sample in corpus["answers"]:
        require_text(sample.get("question"), "Each answer sample requires a question.")
        sources = validate_source_keys(sample.get("expectedSourceKeys", []), "answer")
        if "shouldAnswer" not in sample:
            sample["shouldAnswer"] = len(sources) > 0
        if not isinstance(sample["shouldAnswer"], bool):
            raise EvaluationError("Each answer sample shouldAnswer flag must be boolean.")
        if sample["shouldAnswer"] and not sources:
            raise EvaluationError("Answer samples that expect an answer require expectedSourceKeys.")
        if not sample["shouldAnswer"] and sources:
            raise EvaluationError("Refusal samples must not declare expectedSourceKeys.")
        if not sample["shouldAnswer"] and "expectedQuoteContains" in sample:
            raise EvaluationError("Refusal samples must not declare expectedQuoteContains.")
        contains = sample.get("expectedQuoteContains")
        if contains is not None:
            phrases = [contains] if isinstance(contains, str) else contains
            if not isinstance(phrases, list) or not phrases or any(
                    not isinstance(phrase, str) or not phrase.strip() for phrase in phrases):
                raise EvaluationError("expectedQuoteContains must contain non-blank strings.")
        if "topK" in sample and (not isinstance(sample["topK"], int)
                                 or sample["topK"] < 1 or sample["topK"] > 20):
            raise EvaluationError("Answer sample topK must be between 1 and 20.")
    for sample in corpus["capabilities"]:
        require_text(sample.get("capabilityId"), "Each capability sample requires capabilityId.")
        version = sample.get("version", 1)
        if not isinstance(version, int) or version < 1:
            raise EvaluationError("Capability sample version must be a positive integer.")
        sample["version"] = version
        if not isinstance(sample.get("input"), dict):
            raise EvaluationError("Each capability sample requires an object input.")
        expected_fields = sample.get("expectedFields", [])
        if not isinstance(expected_fields, list):
            raise EvaluationError("expectedFields must be a list.")
        for field in expected_fields:
            if not isinstance(field, dict) or not isinstance(field.get("name"), str):
                raise EvaluationError("Each expected field requires a name.")
            if "equals" not in field and "value" not in field:
                raise EvaluationError("Each expected field requires equals or value.")
    if not any(corpus[section] for section in ("retrieval", "answers", "capabilities")):
        raise EvaluationError("The corpus contains no retrieval, answer or capability samples.")
    if corpus.get("thresholds") is not None:
        normalize_thresholds(corpus["thresholds"])


def require_text(value: Any, message: str) -> None:
    if not isinstance(value, str) or not value.strip():
        raise EvaluationError(message)


def validate_source_keys(value: Any, section: str) -> list[str]:
    if not isinstance(value, list) or any(not isinstance(key, str) or not key.strip() for key in value):
        raise EvaluationError(f"Each {section} sample requires a list of non-blank expectedSourceKeys.")
    if len(set(value)) != len(value):
        raise EvaluationError(f"Each {section} sample must not repeat expectedSourceKeys.")
    return value


def chunks(values: list[dict[str, Any]], size: int) -> list[list[dict[str, Any]]]:
    return [values[index:index + size] for index in range(0, len(values), size)]


def evaluate_retrieval(base_url: str, application: str, space: str, token: str | None,
                       samples: list[dict[str, Any]], default_top_k: int) -> dict[str, Any]:
    aggregated: dict[str, dict[str, Any]] = {
        "lexical": {"scores": [], "latencies": [], "batchP95": [], "exactLatency": True},
        "hybrid": {"scores": [], "latencies": [], "batchP95": [], "exactLatency": True},
    }
    revisions: set[Any] = set()
    embedding_models: set[str] = set()
    errors = 0
    batches = 0
    path = f"/api/v1/apps/{application}/admin/knowledge/{space}/retrieval-comparisons"
    for batch in chunks(samples, 20):
        batches += 1
        top_k = batch_top_k(batch, default_top_k)
        body = {"topK": top_k, "samples": [
            {"query": sample["query"], "expectedSourceKeys": sample["expectedSourceKeys"]}
            for sample in batch
        ]}
        try:
            _, payload = api_request(base_url, path, token, method="POST", body=body, timeout=120)
        except ApiCallError:
            errors += 1
            continue
        if not isinstance(payload, dict):
            errors += 1
            continue
        try:
            model = payload["embeddingModelId"]
            if not isinstance(model, str) or not model:
                raise ValueError
            embedding_models.add(model)
            for kind in ("lexical", "hybrid"):
                result = payload[kind]
                metrics = result["metrics"]
                rows = metrics["results"]
                if not isinstance(rows, list) or len(rows) != len(batch):
                    raise ValueError
                revisions.add(metrics["indexRevision"])
                target = aggregated[kind]
                for row in rows:
                    target["scores"].append({
                        "recallAtK": float(row["recallAtK"]),
                        "reciprocalRank": float(row["reciprocalRank"]),
                        "firstRelevantRank": row.get("firstRelevantRank"),
                        "retrievedChunks": int(row["retrievedChunks"]),
                    })
                sample_latencies = result.get("sampleLatenciesMillis")
                if isinstance(sample_latencies, list) and len(sample_latencies) == len(batch):
                    target["latencies"].extend(float(value) for value in sample_latencies)
                else:
                    target["exactLatency"] = False
                    target["batchP95"].append(float(result["p95Millis"]))
        except (KeyError, TypeError, ValueError):
            errors += 1
    result: dict[str, Any] = {
        "requestedSamples": len(samples),
        "batches": batches,
        "errorCount": errors,
        "topK": default_top_k,
        "indexStable": len(revisions) == 1,
        "embeddingModelStable": len(embedding_models) == 1,
        "indexRevisions": sorted(revisions, key=str),
        "embeddingModels": sorted(embedding_models),
    }
    for kind in ("lexical", "hybrid"):
        target = aggregated[kind]
        rows = target["scores"]
        count = len(rows)
        path_result = {
            "sampleCount": count,
            "recallAtK": round(sum(row["recallAtK"] for row in rows) / count, 6) if count else None,
            "mrrAtK": round(sum(row["reciprocalRank"] for row in rows) / count, 6) if count else None,
            "hitRateAtK": ratio(sum(row["firstRelevantRank"] is not None for row in rows), count),
            "emptyResultRate": ratio(sum(row["retrievedChunks"] == 0 for row in rows), count),
            "exactSampleLatenciesAvailable": bool(target["exactLatency"] and count),
            "topK": default_top_k,
        }
        path_result.update(latency_summary(target["latencies"]) if target["exactLatency"] else {
            "latencySampleCount": count,
            "p50Millis": None,
            "p95Millis": max(target["batchP95"]) if target["batchP95"] else None,
            "p99Millis": None,
        })
        if not target["exactLatency"] and count:
            path_result["p95Scope"] = "maximum batch P95; exact sample latencies unavailable"
        result[kind] = path_result
    result["deltaHybridMinusLexical"] = {
        metric: round(result["hybrid"][metric] - result["lexical"][metric], 6)
        if result["hybrid"].get(metric) is not None and result["lexical"].get(metric) is not None else None
        for metric in ("recallAtK", "mrrAtK", "hitRateAtK", "emptyResultRate")
    }
    result["complete"] = (
        errors == 0
        and result["lexical"]["sampleCount"] == len(samples)
        and result["hybrid"]["sampleCount"] == len(samples)
        and result["indexStable"]
        and result["embeddingModelStable"]
    )
    return result


def batch_top_k(batch: list[dict[str, Any]], default_top_k: int) -> int:
    values = [sample.get("topK", default_top_k) for sample in batch]
    if any(not isinstance(value, int) or value < 1 or value > 50 for value in values):
        raise EvaluationError("Retrieval topK values must be between 1 and 50.")
    if len(set(values)) != 1:
        raise EvaluationError("Each retrieval comparison batch must use one topK value.")
    return values[0]


def evaluate_answers(base_url: str, application: str, space: str, token: str | None,
                     samples: list[dict[str, Any]], default_top_k: int) -> dict[str, Any]:
    path = f"/api/v1/apps/{application}/knowledge/{space}/answers"
    latency_values: list[float] = []
    errors = 0
    passed = 0
    total_expected = matched_expected = total_citations = matched_citations = valid_citations = 0
    refusal_total = refusal_correct = 0
    quote_labeled = quote_matches = 0
    index_revisions: set[int] = set()
    for sample in samples:
        top_k = sample.get("topK", default_top_k)
        if not isinstance(top_k, int) or top_k < 1 or top_k > 20:
            raise EvaluationError("Answer topK values must be between 1 and 20.")
        expected_sources = set(sample["expectedSourceKeys"])
        quote_labeled_here = "expectedQuoteContains" in sample
        if sample["shouldAnswer"]:
            total_expected += len(expected_sources)
        else:
            refusal_total += 1
        if quote_labeled_here:
            quote_labeled += 1
        body = {"question": sample["question"], "topK": top_k,
                "localSelection": bool(sample.get("localSelection", False))}
        started = time.perf_counter()
        try:
            _, payload = api_request(base_url, path, token, method="POST", body=body, timeout=120)
            latency_values.append((time.perf_counter() - started) * 1000)
        except ApiCallError:
            errors += 1
            continue
        if not isinstance(payload, dict):
            errors += 1
            continue
        outcome = payload.get("outcome")
        citations = payload.get("citations")
        if not isinstance(citations, list) or any(not isinstance(item, dict) for item in citations):
            errors += 1
            continue
        cited_sources: list[str] = []
        sample_valid = True
        for number, citation in enumerate(citations, start=1):
            valid, source = valid_citation(citation, number)
            sample_valid &= valid
            revision = citation.get("indexRevision")
            if isinstance(revision, int) and not isinstance(revision, bool) and revision >= 0:
                index_revisions.add(revision)
            if isinstance(source, str):
                cited_sources.append(source)
                total_citations += 1
                if source in expected_sources:
                    matched_citations += 1
                if valid:
                    valid_citations += 1
            else:
                total_citations += 1
                sample_valid = False
        cited_set = set(cited_sources)
        matched = len(expected_sources & cited_set)
        if sample["shouldAnswer"]:
            matched_expected += matched
            coverage_complete = matched == len(expected_sources)
            precision_complete = len(citations) == matched
        else:
            coverage_complete = True
            precision_complete = len(citations) == 0
        quote_ok = True
        if quote_labeled_here:
            phrases = sample["expectedQuoteContains"]
            phrases = [phrases] if isinstance(phrases, str) else phrases
            combined = "\n".join(str(item.get("quote", "")) for item in citations)
            quote_ok = all(phrase in combined for phrase in phrases)
            if quote_ok:
                quote_matches += 1
        expected_outcome = "COMPLETE" if sample["shouldAnswer"] else "INSUFFICIENT_EVIDENCE"
        outcome_ok = outcome == expected_outcome
        if not sample["shouldAnswer"] and outcome_ok and not citations:
            refusal_correct += 1
        if sample_valid and outcome_ok and coverage_complete and precision_complete and quote_ok:
            passed += 1
    return {
        "sampleCount": len(samples),
        "errorCount": errors,
        "successRate": ratio(passed, len(samples)),
        "citationCoverage": ratio(matched_expected, total_expected),
        "citationPrecision": ratio(matched_citations, total_citations),
        "refusalAccuracy": ratio(refusal_correct, refusal_total),
        "quoteIntegrityRate": ratio(valid_citations, total_citations),
        "quoteExpectationMatchRate": ratio(quote_matches, quote_labeled),
        "quoteExpectationSampleCount": quote_labeled,
        "indexRevisions": sorted(index_revisions),
        "indexStable": len(index_revisions) <= 1,
        **latency_summary(latency_values),
    }


def valid_uuid(value: Any) -> bool:
    if not isinstance(value, str):
        return False
    try:
        uuid.UUID(value)
        return True
    except ValueError:
        return False


def valid_citation(citation: dict[str, Any], number: int) -> tuple[bool, Any]:
    source = citation.get("sourceKey")
    quote = citation.get("quote")
    start = citation.get("startOffset")
    end = citation.get("endOffset")
    valid = (
        isinstance(source, str) and bool(source.strip())
        and isinstance(quote, str) and bool(quote.strip())
        and isinstance(start, int) and not isinstance(start, bool)
        and isinstance(end, int) and not isinstance(end, bool)
        and 0 <= start < end and end - start == len(quote.encode("utf-16-le")) // 2
        and citation.get("number") == number
        and isinstance(citation.get("documentRevision"), int)
        and not isinstance(citation.get("documentRevision"), bool)
        and citation["documentRevision"] >= 1
        and isinstance(citation.get("indexRevision"), int)
        and not isinstance(citation.get("indexRevision"), bool)
        and citation["indexRevision"] >= 0
        and valid_uuid(citation.get("chunkId"))
        and valid_uuid(citation.get("documentId"))
        and isinstance(citation.get("title"), str)
        and bool(citation["title"].strip())
    )
    return bool(valid), source if isinstance(source, str) else None


def evaluate_capabilities(base_url: str, application: str, token: str | None,
                          samples: list[dict[str, Any]], default_timeout: float) -> dict[str, Any]:
    nonce = secrets.token_hex(8)
    passed = successes = errors = latency_count = 0
    field_total = field_matches = 0
    evidence_total = evidence_passed = 0
    span_total = span_valid = 0
    latency_values: list[float] = []
    model_latencies: dict[str, list[float]] = defaultdict(list)
    cost_by_currency: dict[str, dict[str, Any]] = defaultdict(lambda: {
        "costMicrounits": 0, "pricedRuns": 0, "estimatedRuns": 0, "inputTokens": 0, "outputTokens": 0,
    })
    run_error_codes: Counter[str] = Counter()
    failure_codes: Counter[str] = Counter()
    models: Counter[str] = Counter()
    passed_by_currency: Counter[str] = Counter()
    usage_runs = priced_runs = estimated_runs = fallback_runs = degraded_runs = 0
    input_tokens = output_tokens = provider_attempts = failed_provider_attempts = 0
    provider_request_ids: list[dict[str, Any]] = []
    runs_without_provider_id = 0
    zero_cost_without_provider_id = 0
    completed_runs = 0

    for index, sample in enumerate(samples):
        timeout = float(sample.get("timeoutSeconds", default_timeout))
        started = time.perf_counter()
        try:
            run = submit_and_wait(base_url, application, token, sample, timeout,
                                  f"readiness-{nonce}-{index}")
        except (ApiCallError, EvaluationError):
            errors += 1
            continue
        elapsed = (time.perf_counter() - started) * 1000
        latency_values.append(elapsed)
        latency_count += 1
        completed_runs += 1
        passed_sample, checks = evaluate_capability_run(sample, run)
        field_total += checks["fieldTotal"]
        field_matches += checks["fieldMatches"]
        evidence_total += checks["evidenceTotal"]
        evidence_passed += checks["evidencePassed"]
        span_total += checks["spanTotal"]
        span_valid += checks["spanValid"]
        if passed_sample:
            passed += 1
        if run.get("status") == "SUCCEEDED":
            successes += 1
        elif isinstance(run.get("errorCode"), str):
            run_error_codes[safe_error_code(run["errorCode"])] += 1
        usage = run.get("usage")
        if not isinstance(usage, dict) or not usage:
            if sample.get("expectedStatus", "SUCCEEDED") == "SUCCEEDED":
                errors += 1
            continue
        model_value = usage.get("model")
        currency_value = usage.get("currency")
        cost = strict_non_negative_int(usage.get("costMicrounits"))
        input_count = strict_non_negative_int(usage.get("inputTokens"))
        output_count = strict_non_negative_int(usage.get("outputTokens"))
        attempt_count = strict_non_negative_int(usage.get("providerAttempts"))
        failed_attempt_count = strict_non_negative_int(usage.get("failedProviderAttempts"))
        pricing = usage.get("pricingConfigured")
        estimated = usage.get("estimated")
        fallback = usage.get("fallbackUsed")
        degraded = usage.get("degraded")
        codes = usage.get("failureCodes")
        provider_id = usage.get("providerRequestId")
        usage_valid = (
            isinstance(model_value, str) and bool(model_value.strip())
            and isinstance(currency_value, str) and len(currency_value.strip()) == 3
            and cost is not None and input_count is not None and output_count is not None
            and attempt_count is not None and failed_attempt_count is not None
            and isinstance(pricing, bool) and isinstance(estimated, bool)
            and isinstance(fallback, bool) and isinstance(degraded, bool)
            and isinstance(codes, list)
            and all(isinstance(code, str) and re.fullmatch(r"[A-Z][A-Z0-9_]{0,79}", code) for code in codes)
            and isinstance(provider_id, str)
        )
        if not usage_valid:
            if sample.get("expectedStatus", "SUCCEEDED") == "SUCCEEDED":
                errors += 1
            continue
        usage_runs += 1
        model = safe_label(model_value)
        models[model] += 1
        model_latencies[model].append(elapsed)
        currency = currency_value.strip().upper()
        if passed_sample:
            passed_by_currency[currency] += 1
        priced_runs += int(pricing)
        estimated_runs += int(estimated)
        fallback_runs += int(fallback)
        degraded_runs += int(degraded)
        input_tokens += input_count
        output_tokens += output_count
        provider_attempts += attempt_count
        failed_provider_attempts += failed_attempt_count
        for code in codes:
            failure_codes[code] += 1
        bucket = cost_by_currency[currency]
        bucket["costMicrounits"] += cost
        bucket["pricedRuns"] += int(pricing)
        bucket["estimatedRuns"] += int(estimated)
        bucket["inputTokens"] += input_count
        bucket["outputTokens"] += output_count
        provider_id = provider_id.strip()
        if provider_id:
            provider_request_ids.append({
                "providerRequestId": provider_id, "costMicrounits": cost, "currency": currency,
                "pricingConfigured": pricing, "estimated": estimated,
            })
        else:
            runs_without_provider_id += 1
            if pricing and not estimated and cost == 0:
                zero_cost_without_provider_id += 1

    for currency, bucket in cost_by_currency.items():
        successes_in_currency = passed_by_currency[currency]
        bucket["costMicrounitsPerSuccess"] = (
            round(bucket["costMicrounits"] / successes_in_currency, 3) if successes_in_currency else None)
    model_summary = {
        model: {
            "runsWithUsage": count,
            **latency_summary(model_latencies[model]),
        }
        for model, count in models.items()
    }
    report = {
        "sampleCount": len(samples),
        "errorCount": errors,
        "successRate": ratio(passed, len(samples)),
        "successfulRuns": successes,
        "fieldAccuracy": ratio(field_matches, field_total),
        "labelledFieldCount": field_total,
        "evidenceCompleteness": ratio(evidence_passed, evidence_total),
        "requiredEvidenceCount": evidence_total,
        "evidenceSpanValidityRate": ratio(span_valid, span_total),
        "evidenceSpanCount": span_total,
        "usage": {
            "runsWithUsage": usage_runs,
            "pricedRuns": priced_runs,
            "estimatedRuns": estimated_runs,
            "inputTokens": input_tokens,
            "outputTokens": output_tokens,
            "providerAttempts": provider_attempts,
            "failedProviderAttempts": failed_provider_attempts,
            "fallbackRuns": fallback_runs,
            "degradedRuns": degraded_runs,
            "runsWithoutProviderRequestId": runs_without_provider_id,
            "zeroCostWithoutProviderId": zero_cost_without_provider_id,
            "costByCurrency": dict(sorted(cost_by_currency.items())),
            "failureCodes": dict(sorted(failure_codes.items())),
        },
        "runErrorCodes": dict(sorted(run_error_codes.items())),
        "models": model_summary,
        **latency_summary(latency_values),
    }
    accounting = {
        "providerRequests": provider_request_ids,
        "usageRuns": usage_runs,
        "pricedRuns": priced_runs,
        "estimatedRuns": estimated_runs,
        "runsWithoutProviderRequestId": runs_without_provider_id,
        "zeroCostWithoutProviderId": zero_cost_without_provider_id,
        "completedRuns": completed_runs,
        "currencies": sorted(cost_by_currency.keys()),
    }
    return {"report": report, "accounting": accounting}


def submit_and_wait(base_url: str, application: str, token: str | None,
                    sample: dict[str, Any], timeout: float, idempotency_key: str) -> dict[str, Any]:
    path = (f"/api/v1/apps/{application}/capabilities/{sample['capabilityId']}"
            f"/versions/{sample['version']}/runs")
    body = {"input": sample["input"], "mode": "ASYNC", "options": sample.get("options", {})}
    _, receipt = api_request(base_url, path, token, method="POST", body=body, timeout=60,
                             extra_headers={"Idempotency-Key": idempotency_key})
    if not isinstance(receipt, dict) or not isinstance(receipt.get("runId"), str):
        raise EvaluationError("Capability submission did not return a runId.")
    deadline = time.monotonic() + timeout
    run_path = f"/api/v1/apps/{application}/runs/{receipt['runId']}"
    while True:
        _, run = api_request(base_url, run_path, token, timeout=30)
        if not isinstance(run, dict) or not isinstance(run.get("status"), str):
            raise EvaluationError("Capability run response is invalid.")
        if run["status"] in TERMINAL_RUN_STATUSES:
            return run
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise EvaluationError("Capability run did not finish before the sample deadline.")
        time.sleep(min(0.5, remaining))


def evaluate_capability_run(sample: dict[str, Any],
                            run: dict[str, Any]) -> tuple[bool, dict[str, int]]:
    checks = {"fieldTotal": 0, "fieldMatches": 0, "evidenceTotal": 0,
              "evidencePassed": 0, "spanTotal": 0, "spanValid": 0}
    expected_status = sample.get("expectedStatus", "SUCCEEDED")
    passed = run.get("status") == expected_status
    if expected_status != "SUCCEEDED":
        if sample.get("expectedErrorCode") is not None:
            passed &= run.get("errorCode") == sample["expectedErrorCode"]
        return bool(passed), checks
    passed &= run.get("outcome") == sample.get("expectedOutcome", "COMPLETE")
    output = run.get("output")
    if not isinstance(output, dict):
        return False, checks
    if "expectedOutput" in sample:
        passed &= subset_match(sample["expectedOutput"], output)
    expected_fields = sample.get("expectedFields", [])
    actual_fields = output.get("fields") if isinstance(output.get("fields"), dict) else {}
    validation = run.get("validation") if isinstance(run.get("validation"), dict) else {}
    evidence_rows = validation.get("fieldEvidence")
    evidence_rows = evidence_rows if isinstance(evidence_rows, list) else []
    evidence_by_name = {
        row.get("field"): row for row in evidence_rows
        if isinstance(row, dict) and isinstance(row.get("field"), str)
    }
    source_text = sample.get("input", {}).get("text")
    for expected in expected_fields:
        name = expected["name"]
        expected_value = expected["equals"] if "equals" in expected else expected["value"]
        checks["fieldTotal"] += 1
        value_matches = name in actual_fields and deep_equal(actual_fields[name], expected_value)
        if value_matches:
            checks["fieldMatches"] += 1
        passed &= value_matches
        if expected.get("evidenceRequired", True):
            checks["evidenceTotal"] += 1
            evidence = evidence_by_name.get(name)
            evidence_ok = expected_value is None and evidence is not None and evidence.get("status") == "MISSING"
            if expected_value is not None:
                evidence_ok = evidence is not None and evidence.get("status") == "FOUND" and valid_span(
                    evidence, source_text)
            if evidence_ok:
                checks["evidencePassed"] += 1
            passed &= evidence_ok
    for row in evidence_rows:
        if isinstance(row, dict) and row.get("status") == "FOUND":
            checks["spanTotal"] += 1
            if valid_span(row, source_text):
                checks["spanValid"] += 1
    return bool(passed), checks


def valid_span(row: dict[str, Any], source_text: Any) -> bool:
    if not isinstance(source_text, str):
        return False
    start = row.get("startOffset")
    end = row.get("endOffset")
    text = row.get("text")
    if not (isinstance(start, int) and isinstance(end, int) and isinstance(text, str)
            and 0 <= start < end and text):
        return False
    encoded = source_text.encode("utf-16-le")
    if end * 2 > len(encoded):
        return False
    try:
        return encoded[start * 2:end * 2].decode("utf-16-le", errors="strict") == text
    except UnicodeDecodeError:
        return False


def subset_match(expected: Any, actual: Any) -> bool:
    if isinstance(expected, dict):
        return isinstance(actual, dict) and all(
            key in actual and subset_match(value, actual[key]) for key, value in expected.items())
    if isinstance(expected, list):
        return isinstance(actual, list) and len(expected) == len(actual) and all(
            subset_match(left, right) for left, right in zip(expected, actual))
    return deep_equal(expected, actual)


def deep_equal(left: Any, right: Any) -> bool:
    if isinstance(left, bool) or isinstance(right, bool):
        return type(left) is type(right) and left == right
    if isinstance(left, (int, float)) and isinstance(right, (int, float)):
        return float(left) == float(right)
    if isinstance(left, dict) and isinstance(right, dict):
        return left.keys() == right.keys() and all(deep_equal(left[key], right[key]) for key in left)
    if isinstance(left, list) and isinstance(right, list):
        return len(left) == len(right) and all(deep_equal(a, b) for a, b in zip(left, right))
    return left == right


def strict_non_negative_int(value: Any) -> int | None:
    return value if isinstance(value, int) and not isinstance(value, bool) and value >= 0 else None


def safe_error_code(value: str) -> str:
    return value if re.fullmatch(r"[A-Z][A-Z0-9_]{0,79}", value) else "INVALID_ERROR_CODE"


def safe_label(value: Any, fallback: str = "unknown") -> str:
    if not isinstance(value, str):
        return fallback
    normalized = " ".join(value.split())[:160]
    return normalized or fallback


def load_provider_billing(path: str) -> tuple[str | None, dict[str, int]]:
    try:
        payload = json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise EvaluationError("The provider billing file could not be parsed.") from error
    currency = None
    entries = payload
    if isinstance(payload, dict):
        currency = payload.get("currency")
        entries = payload.get("entries", [])
    if currency is not None and (not isinstance(currency, str) or len(currency.strip()) != 3):
        raise EvaluationError("Provider billing currency must be a three-letter code.")
    currency = currency.strip().upper() if isinstance(currency, str) else None
    if not isinstance(entries, list):
        raise EvaluationError("Provider billing entries must be a list.")
    costs: dict[str, int] = {}
    for entry in entries:
        if not isinstance(entry, dict):
            raise EvaluationError("Each provider billing entry must be an object.")
        provider_id = entry.get("providerRequestId")
        cost = entry.get("costMicrounits")
        entry_currency = entry.get("currency", currency)
        if not isinstance(provider_id, str) or not provider_id.strip() or provider_id in costs:
            raise EvaluationError("Provider billing entries require unique providerRequestId values.")
        if not isinstance(cost, int) or isinstance(cost, bool) or cost < 0:
            raise EvaluationError("Provider billing costMicrounits must be a non-negative integer.")
        if entry_currency is not None:
            if not isinstance(entry_currency, str) or len(entry_currency.strip()) != 3:
                raise EvaluationError("Provider billing entry currency must be a three-letter code.")
            entry_currency = entry_currency.strip().upper()
        if currency is None:
            currency = entry_currency
        elif entry_currency is not None and entry_currency != currency:
            raise EvaluationError("Provider billing entries must use the document currency.")
        costs[provider_id] = cost
    return currency, costs


def reconcile_billing(path: str | None, accounting: dict[str, Any]) -> dict[str, Any]:
    if not path:
        return {"provided": False, "reconciled": False, "reason": "provider billing file not supplied"}
    billing_currency, billed = load_provider_billing(path)
    requests = accounting["providerRequests"]
    counts = Counter(item["providerRequestId"] for item in requests)
    duplicates = sum(1 for count in counts.values() if count > 1)
    ledger: dict[str, dict[str, Any]] = {}
    for item in requests:
        ledger.setdefault(item["providerRequestId"], item)
    missing_from_billing = len(set(ledger) - set(billed))
    missing_from_runs = len(set(billed) - set(ledger))
    matched_ids = set(ledger) & set(billed)
    ledger_total = sum(ledger[key]["costMicrounits"] for key in matched_ids)
    billed_total = sum(billed[key] for key in matched_ids)
    run_currencies = set(accounting["currencies"])
    currency_consistent = (
        len(run_currencies) == 1 and billing_currency is not None and run_currencies == {billing_currency})
    zero_cost_without_provider_id = accounting.get("zeroCostWithoutProviderId", 0)
    missing_provider_ids_unreconciled = (
        accounting["runsWithoutProviderRequestId"] - zero_cost_without_provider_id)
    mismatches = sum(ledger[key]["costMicrounits"] != billed[key] for key in matched_ids)
    variance = ledger_total - billed_total
    reconciled = (
        not duplicates
        and missing_from_billing == 0
        and missing_from_runs == 0
        and missing_provider_ids_unreconciled == 0
        and accounting["usageRuns"] == accounting["completedRuns"]
        and accounting["usageRuns"] > 0
        and accounting["usageRuns"] == accounting["pricedRuns"]
        and accounting["estimatedRuns"] == 0
        and currency_consistent
        and mismatches == 0 and variance == 0
    )
    return {
        "provided": True,
        "reconciled": reconciled,
        "matchedRequests": len(matched_ids),
        "amountMismatches": mismatches,
        "missingFromBilling": missing_from_billing,
        "billingEntriesWithoutRun": missing_from_runs,
        "duplicateRunRequestIds": duplicates,
        "runsWithoutProviderRequestId": accounting["runsWithoutProviderRequestId"],
        "zeroCostWithoutProviderId": zero_cost_without_provider_id,
        "missingProviderIdsUnreconciled": missing_provider_ids_unreconciled,
        "pricedRuns": accounting["pricedRuns"],
        "estimatedRuns": accounting["estimatedRuns"],
        "currencyConsistent": currency_consistent,
        "currencies": accounting["currencies"],
        "ledgerCostMicrounits": ledger_total,
        "billedCostMicrounits": billed_total,
        "varianceMicrounits": variance,
    }


def normalize_thresholds(raw: Any) -> list[dict[str, Any]]:
    thresholds: list[dict[str, Any]] = []
    if isinstance(raw, list):
        for item in raw:
            if not isinstance(item, dict) or not isinstance(item.get("metric"), str):
                raise EvaluationError("Each threshold requires a metric name.")
            comparators = {key: item[key] for key in COMPARATORS if key in item}
            if len(comparators) != 1 or not isinstance(next(iter(comparators.values())), (int, float)):
                raise EvaluationError("Each threshold requires one numeric comparator.")
            metric, value = next(iter(comparators.items()))
            thresholds.append({"metric": item["metric"], metric: value})
    elif isinstance(raw, dict):
        flatten_thresholds(raw, "", thresholds)
    else:
        raise EvaluationError("Corpus thresholds must be an object or list.")
    if not thresholds:
        raise EvaluationError("Corpus thresholds must not be empty when configured.")
    return thresholds


def flatten_thresholds(raw: dict[str, Any], prefix: str, output: list[dict[str, Any]]) -> None:
    comparators = {key: raw[key] for key in COMPARATORS if key in raw}
    if comparators:
        if len(comparators) != 1 or not isinstance(next(iter(comparators.values())), (int, float)):
            raise EvaluationError("Each threshold requires one numeric comparator.")
        comparator, value = next(iter(comparators.items()))
        if not prefix:
            raise EvaluationError("Threshold leaves require a metric path.")
        output.append({"metric": prefix, comparator: value})
        return
    for key, value in raw.items():
        if not isinstance(key, str) or not isinstance(value, dict):
            raise EvaluationError("Threshold definitions must be nested objects or comparator leaves.")
        flatten_thresholds(value, f"{prefix}.{key}".lstrip("."), output)


def metric_value(report: dict[str, Any], metric: str) -> Any:
    value: Any = report
    for part in metric.split("."):
        if not isinstance(value, dict) or part not in value:
            return None
        value = value[part]
    return value


def evaluate_thresholds(report: dict[str, Any], thresholds: list[dict[str, Any]]) -> list[dict[str, Any]]:
    results = []
    for threshold in thresholds:
        metric = threshold["metric"]
        comparator = next(key for key in COMPARATORS if key in threshold)
        expected = threshold[comparator]
        actual = metric_value(report, metric)
        passed = False
        if isinstance(actual, (int, float)) and not isinstance(actual, bool):
            passed = {
                "gte": actual >= expected,
                "gt": actual > expected,
                "lte": actual <= expected,
                "lt": actual < expected,
                "eq": actual == expected,
            }[comparator]
        results.append({"metric": metric, "comparator": comparator, "threshold": expected,
                        "actual": actual, "passed": bool(passed)})
    return results


def source_metadata() -> dict[str, Any]:
    try:
        commit = subprocess.run(["git", "-C", str(ROOT), "rev-parse", "HEAD"], capture_output=True,
                                text=True, timeout=5, check=True).stdout.strip()
        dirty = bool(subprocess.run(["git", "-C", str(ROOT), "status", "--porcelain"],
                                    capture_output=True, text=True, timeout=5, check=True).stdout.strip())
        return {"commit": commit or None, "dirty": dirty}
    except (OSError, subprocess.SubprocessError):
        return {"commit": None, "dirty": None}


def build_report(args: argparse.Namespace, corpus: dict[str, Any], corpus_sha256: str,
                 health: dict[str, Any]) -> tuple[dict[str, Any], dict[str, Any]]:
    token = read_token(args.token_file)
    top_k = args.top_k or corpus.get("topK", 10)
    if not isinstance(top_k, int) or top_k < 1 or top_k > 50:
        raise EvaluationError("topK must be between 1 and 50.")
    space = args.space or corpus.get("spaceKey")
    if (corpus["retrieval"] or corpus["answers"]) and not space:
        raise EvaluationError("Knowledge evaluation requires --space or corpus spaceKey.")
    total_errors = 0
    report: dict[str, Any] = {
        "schemaVersion": 1,
        "generatedAt": utc_now(),
        "implementation": "dev/check-model-readiness.py",
        "classification": corpus["classification"],
        "acceptanceEligible": False,
        "corpus": {
            "name": corpus["name"],
            "version": str(corpus["version"]),
            "sha256": corpus_sha256,
            "provenanceDeclared": bool(corpus.get("provenance")),
            "sampleCounts": {
                "retrieval": len(corpus["retrieval"]),
                "answers": len(corpus["answers"]),
                "capabilities": len(corpus["capabilities"]),
            },
        },
        "source": source_metadata(),
        "target": {
            "provider": args.provider,
            "application": args.application,
            "environmentLabel": safe_label(args.environment_label, "unspecified"),
            "modelLabel": safe_label(args.model_label, "unspecified"),
            "embeddingLabel": safe_label(args.embedding_label, "unspecified"),
            "serverHealth": {
                "status": health.get("status") if isinstance(health, dict) else None,
                "service": health.get("service") if isinstance(health, dict) else None,
            },
        },
    }
    accounting: dict[str, Any] = {
        "providerRequests": [], "usageRuns": 0, "pricedRuns": 0,
        "estimatedRuns": 0, "runsWithoutProviderRequestId": 0, "zeroCostWithoutProviderId": 0,
        "completedRuns": 0, "currencies": [],
    }
    if corpus["answers"] and top_k > 20:
        raise EvaluationError("topK must be 20 or lower when answer samples are present.")
    if corpus["retrieval"]:
        report["retrieval"] = evaluate_retrieval(
            args.base_url, args.application, space, token, corpus["retrieval"], top_k)
        total_errors += report["retrieval"]["errorCount"]
    if corpus["answers"]:
        report["answers"] = evaluate_answers(
            args.base_url, args.application, space, token, corpus["answers"], top_k)
        total_errors += report["answers"]["errorCount"]
    if corpus["capabilities"]:
        capability_evaluation = evaluate_capabilities(
            args.base_url, args.application, token, corpus["capabilities"], args.run_timeout)
        report["capabilities"] = capability_evaluation["report"]
        accounting = capability_evaluation["accounting"]
        total_errors += report["capabilities"]["errorCount"]
        if args.provider != "ollama":
            accounting["zeroCostWithoutProviderId"] = 0
        report["billingReconciliation"] = reconcile_billing(args.provider_billing, accounting)

    thresholds = normalize_thresholds(corpus["thresholds"]) if corpus.get("thresholds") else []
    threshold_results = evaluate_thresholds(report, thresholds)
    report["thresholdResults"] = threshold_results
    blockers: list[str] = []
    if report["classification"] != "target":
        blockers.append("corpus_is_not_target_data")
    if args.provider == "unspecified":
        blockers.append("provider_unspecified")
    if not all(corpus.get(section) for section in ("retrieval", "answers", "capabilities")):
        blockers.append("incomplete_evaluation_coverage")
    if "retrieval" in report and not report["retrieval"].get("complete"):
        blockers.append("incomplete_retrieval")
    if not corpus.get("provenance"):
        blockers.append("target_provenance_missing")
    if not report["source"].get("commit"):
        blockers.append("source_commit_missing")
    if report["source"].get("dirty") is not False:
        blockers.append("source_tree_dirty_or_unknown")
    if total_errors:
        blockers.append("evaluation_errors")
    if "retrieval" in report and not report["retrieval"].get("indexStable"):
        blockers.append("retrieval_index_changed")
    if "answers" in report and not report["answers"].get("indexStable"):
        blockers.append("answers_index_changed")
    if not thresholds:
        blockers.append("acceptance_thresholds_missing")
    elif not all(item["passed"] for item in threshold_results):
        blockers.append("acceptance_threshold_failed")
    if corpus["capabilities"] and not report.get("billingReconciliation", {}).get("reconciled"):
        blockers.append("provider_billing_not_reconciled")
    automated_gate = report["classification"] == "target" and not blockers
    report["acceptanceEligible"] = automated_gate
    report["evidenceStatus"] = (
        "AUTOMATED_TARGET_GATE_PASSED" if automated_gate
        else "NOT_TARGET_ACCEPTANCE_EVIDENCE" if report["classification"] != "target"
        else "AUTOMATED_TARGET_GATE_BLOCKED"
    )
    report["gateBlockers"] = blockers
    report["productionReleaseAuthorized"] = False
    report["reviewStatus"] = (
        "REQUIRES_PRODUCTION_READINESS_REVIEW" if automated_gate else "NOT_READY_FOR_RELEASE_REVIEW"
    )
    report["unverified"] = [
        "Human domain review and factual support beyond supplied labels are not automated.",
        "This report never grants production release authorization.",
    ]
    if report["classification"] != "target":
        report["unverified"].append("Smoke or synthetic data cannot satisfy target-environment acceptance.")
    if corpus["capabilities"] and not report.get("billingReconciliation", {}).get("reconciled"):
        report["unverified"].append("Provider billing was not fully reconciled for the evaluated runs.")
    if "retrieval" in report:
        report["unverified"].append("Embedding quality is measured only through the active hybrid index.")
    return report, {"errors": total_errors, "automatedGate": automated_gate}


def markdown_report(report: dict[str, Any]) -> str:
    lines = [
        "# 模型质量与成本评测报告",
        "",
        f"- 生成时间：`{report['generatedAt']}`",
        f"- 证据状态：`{report['evidenceStatus']}`",
        f"- 语料分类：`{report['classification']}`，目标验收资格：`{str(report['acceptanceEligible']).lower()}`",
        f"- 语料：`{report['corpus']['name']}` v{report['corpus']['version']}，SHA-256 `{report['corpus']['sha256']}`",
        f"- 代码提交：`{report['source'].get('commit') or 'unknown'}`，未提交改动：`{report['source'].get('dirty')}`",
        f"- 目标标签：`{report['target'].get('environmentLabel')}`，模型：`{report['target'].get('modelLabel')}`，向量：`{report['target'].get('embeddingLabel')}`",
        "- 生产发布授权：`false`（自动化报告不是发布批准）",
        "",
        "## 语料与执行",
        "",
        "| 范围 | 样本 | 执行错误 |",
        "|---|---:|---:|",
    ]
    counts = report["corpus"]["sampleCounts"]
    lines.append(f"| 检索 | {counts['retrieval']} | "
                 f"{report.get('retrieval', {}).get('errorCount', 0)} |")
    lines.append(f"| 问答 | {counts['answers']} | "
                 f"{report.get('answers', {}).get('errorCount', 0)} |")
    lines.append(f"| 能力 | {counts['capabilities']} | "
                 f"{report.get('capabilities', {}).get('errorCount', 0)} |")
    if "retrieval" in report:
        retrieval = report["retrieval"]
        lines += [
            "", "## 检索", "",
            f"Top K=`{retrieval['topK']}`，代次稳定=`{str(retrieval['indexStable']).lower()}`，"
            f"向量模型=`{', '.join(retrieval['embeddingModels']) or 'unknown'}`。",
            "",
            "| 路径 | Recall@K | MRR@K | 命中率 | 空结果率 | P50 ms | P95 ms | P99 ms |",
            "|---|---:|---:|---:|---:|---:|---:|---:|",
        ]
        for kind in ("lexical", "hybrid"):
            item = retrieval[kind]
            lines.append(f"| {kind} | {fmt(item.get('recallAtK'))} | {fmt(item.get('mrrAtK'))} | "
                         f"{fmt(item.get('hitRateAtK'))} | {fmt(item.get('emptyResultRate'))} | "
                         f"{fmt(item.get('p50Millis'))} | {fmt(item.get('p95Millis'))} | "
                         f"{fmt(item.get('p99Millis'))} |")
    if "answers" in report:
        answers = report["answers"]
        lines += [
            "", "## 带引用问答", "",
            "| 指标 | 值 |", "|---|---:|",
            f"| 任务成功率 | {fmt(answers['successRate'])} |",
            f"| 引用覆盖率 | {fmt(answers['citationCoverage'])} |",
            f"| 引用精确率 | {fmt(answers['citationPrecision'])} |",
            f"| 拒答正确率 | {fmt(answers['refusalAccuracy'])} |",
            f"| 引用偏移/格式完整率 | {fmt(answers['quoteIntegrityRate'])} |",
            f"| 标注摘录匹配率 | {fmt(answers['quoteExpectationMatchRate'])} |",
            f"| 索引代次稳定 | {str(answers['indexStable']).lower()} |",
            f"| P95 ms | {fmt(answers['p95Millis'])} |",
        ]
    if "capabilities" in report:
        capabilities = report["capabilities"]
        usage = capabilities["usage"]
        lines += [
            "", "## 能力、依据与用量", "",
            "| 指标 | 值 |", "|---|---:|",
            f"| 任务成功率 | {fmt(capabilities['successRate'])} |",
            f"| 结构化字段准确率 | {fmt(capabilities['fieldAccuracy'])} |",
            f"| 必填字段依据完整率 | {fmt(capabilities['evidenceCompleteness'])} |",
            f"| 返回依据区间有效率 | {fmt(capabilities['evidenceSpanValidityRate'])} |",
            f"| P95 ms | {fmt(capabilities['p95Millis'])} |",
            f"| 带用量 Run | {usage['runsWithUsage']} |",
            f"| 已配置价格 Run | {usage['pricedRuns']} |",
            f"| 估算/不确定用量 Run | {usage['estimatedRuns']} |",
            f"| 上游尝试/失败尝试 | {usage['providerAttempts']} / {usage['failedProviderAttempts']} |",
            f"| 降级 Run | {usage['degradedRuns']} |",
            f"| 无供应商请求标识的已确认零费用 Run | {usage['zeroCostWithoutProviderId']} |",
        ]
        for currency, bucket in usage["costByCurrency"].items():
            lines.append(f"| {currency} 成本（microunits） | {bucket['costMicrounits']} |")
    if "billingReconciliation" in report:
        billing = report["billingReconciliation"]
        lines += ["", "## 供应商账单对账", "", "| 指标 | 值 |", "|---|---:|"]
        if not billing.get("provided"):
            lines.append("| 状态 | 未提供供应商账单 |")
        else:
            lines += [
                f"| 对账完成 | {str(billing['reconciled']).lower()} |",
                f"| 匹配请求 | {billing['matchedRequests']} |",
                f"| 平台缺失账单项 | {billing['missingFromBilling']} |",
                f"| 账单多出项 | {billing['billingEntriesWithoutRun']} |",
                f"| 无法对账的缺失请求标识 Run | {billing['missingProviderIdsUnreconciled']} |",
                f"| 平台金额（microunits） | {billing['ledgerCostMicrounits']} |",
                f"| 账单金额（microunits） | {billing['billedCostMicrounits']} |",
                f"| 差异（microunits） | {billing['varianceMicrounits']} |",
            ]
    if report["thresholdResults"]:
        lines += ["", "## 门槛检查", "", "| 指标 | 条件 | 实际 | 结果 |", "|---|---:|---:|---|"]
        for item in report["thresholdResults"]:
            lines.append(f"| `{item['metric']}` | {item['comparator']} {item['threshold']} | "
                         f"{fmt(item['actual'])} | {'PASS' if item['passed'] else 'FAIL'} |")
    if report["gateBlockers"]:
        lines += ["", "## 阻断项", ""] + [f"- `{item}`" for item in report["gateBlockers"]]
    lines += ["", "## 未验证边界", ""] + [f"- {item}" for item in report["unverified"]]
    return "\n".join(lines) + "\n"


def fmt(value: Any) -> str:
    return "—" if value is None else str(value)


def write_reports(output_dir: Path, report: dict[str, Any]) -> tuple[Path, Path]:
    output_dir.mkdir(parents=True, exist_ok=True)
    json_path = output_dir / "model-readiness.json"
    markdown_path = output_dir / "model-readiness.md"
    json_temp = json_path.with_suffix(".json.tmp")
    markdown_temp = markdown_path.with_suffix(".md.tmp")
    json_temp.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    markdown_temp.write_text(markdown_report(report), encoding="utf-8")
    os.replace(json_temp, json_path)
    os.replace(markdown_temp, markdown_path)
    return json_path, markdown_path


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default=os.environ.get("PLATFORM_READINESS_BASE_URL", "http://127.0.0.1:8080"))
    parser.add_argument("--application", default="product-a")
    parser.add_argument("--space", help="Knowledge space key for retrieval and answer samples")
    parser.add_argument("--corpus", required=True, help="Target corpus JSON or JSONL path")
    parser.add_argument("--output-dir", required=True)
    parser.add_argument("--token-file", help="File containing one bearer token; value is never written to reports")
    parser.add_argument("--top-k", type=int, help="Override corpus topK for retrieval and answers")
    parser.add_argument("--run-timeout", type=float, default=180, help="Per capability run timeout in seconds")
    parser.add_argument("--provider-billing", help="Provider invoice JSON mapped to providerRequestId")
    parser.add_argument("--environment-label", default="unspecified")
    parser.add_argument("--provider", choices=("deepseek", "ollama", "openai"), default="unspecified")
    parser.add_argument("--model-label", default="unspecified")
    parser.add_argument("--embedding-label", default="unspecified")
    parser.add_argument("--require-target-gate", action="store_true",
                        help="Exit with status 2 unless the automated target gate passes")
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    try:
        corpus, corpus_sha256 = load_corpus(args.corpus)
        _, health = api_request(args.base_url, "/api/v1/health", None, timeout=30)
        if not isinstance(health, dict) or health.get("status") != "UP":
            raise EvaluationError("The platform health endpoint did not report UP.")
        report, outcome = build_report(args, corpus, corpus_sha256, health)
        json_path, markdown_path = write_reports(Path(args.output_dir), report)
    except (EvaluationError, ApiCallError) as error:
        print(f"Model readiness evaluation failed: {error}", file=sys.stderr)
        return 1
    print(f"Wrote {json_path} and {markdown_path}; evidenceStatus={report['evidenceStatus']}; "
          f"executionErrors={outcome['errors']}")
    if outcome["errors"]:
        return 1
    if args.require_target_gate and not outcome["automatedGate"]:
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
