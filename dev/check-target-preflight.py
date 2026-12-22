#!/usr/bin/env python3
"""Secret-free target environment preflight and production configuration checks."""
from __future__ import annotations

import argparse
import datetime
import hashlib
import ipaddress
import json
import math
import os
from pathlib import Path
import re
import stat
import sys
import urllib.parse

SCHEMA_VERSION = 1
MAX_MANIFEST_BYTES = 1_048_576
MAX_PRIVATE_FILE_BYTES = 65_536
MAX_LOG_BYTES = 67_108_864
SAFE_LABEL = re.compile(r"[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,127}")
SAFE_MODEL = re.compile(r"[A-Za-z0-9][A-Za-z0-9._:/-]{0,159}")
SAFE_ENV_KEY = re.compile(r"[A-Z][A-Z0-9_]{1,127}")
SAFE_PORT_NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}")

REQUIRED_DOMAINS = (
    "compute", "database", "storage", "network", "modelEndpoints", "identityProvider",
    "monitoring", "keyManagement", "offsiteStorage", "secrets",
)
REQUIRED_REVIEWERS = ("owner", "reviewer")

REQUIRED_SECRETS = {
    "database-runtime-password": ("runtime_env", ["SPRING_DATASOURCE_PASSWORD"]),
    "database-migrator-password": ("runtime_env", ["SPRING_FLYWAY_PASSWORD"]),
    "model-cloud-api-key": ("runtime_env", ["PLATFORM_MODEL_API_KEY"]),
    "idp-active-signing-key": ("runtime_env", ["PLATFORM_IDP_SYNC_ACTIVE_SECRET"]),
    "idp-previous-signing-key": ("runtime_env", ["PLATFORM_IDP_SYNC_PREVIOUS_SECRET"]),
    "metrics-bearer-token": ("mounted_file", []),
    "backup-encryption-key": ("secret_manager_agent", []),
    "kms-credentials": ("secret_manager_agent", []),
    "offsite-storage-credentials": ("secret_manager_agent", []),
    "tls-private-key": ("mounted_file", []),
}
ALLOWED_DELIVERIES = ("runtime_env", "mounted_file", "secret_manager_agent")
ALLOWED_FILE_MODES = ("0400", "0600")

SECRET_FIELD_NAMES = {
    "password", "passwd", "secret", "token", "apikey", "api_key", "privatekey",
    "private_key", "credentials", "credential", "authorization", "bearer",
    "accesskey", "secretkey", "access_key", "secret_key",
}
SECRET_VALUE_PATTERNS = (
    re.compile(r"-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----"),
    re.compile(r"\bsk-[A-Za-z0-9_-]{16,}\b"),
    re.compile(r"\bAKIA[0-9A-Z]{16}\b"),
    re.compile(r"\bgh[pousr]_[A-Za-z0-9]{20,}\b"),
    re.compile(r"\beyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{4,}\b"),
    re.compile(r"(?i)\bbearer\s+[A-Za-z0-9._~+/-]{16,}"),
    re.compile(r"https?://[^/\s:@]+:[^/\s:@]+@"),
)
PLACEHOLDER_MARKERS = (
    "replace-with", "replace_with", "replaceme", "change-me", "changeme", "change_me",
    "placeholder", "example-secret", "example-password", "your-password", "your-secret",
)

DEFAULTS = {
    "PLATFORM_ENVIRONMENT": "development",
    "PLATFORM_SECURITY_MODE": "development",
    "PLATFORM_SECURITY_AUDIENCE": "ai-capability-platform",
    "PLATFORM_SECURITY_ALLOWED_ORIGINS": "http://localhost:3000,http://localhost:5173",
    "PLATFORM_MODEL_MODE": "stub",
    "PLATFORM_MODEL_BASE_URL": "https://api.openai.com/v1",
    "PLATFORM_MODEL_NAME": "gpt-4.1-mini",
    "PLATFORM_MODEL_MAXIMUM_CONCURRENT_REQUESTS": "32",
    "PLATFORM_MODEL_CONNECT_TIMEOUT": "PT5S",
    "PLATFORM_MODEL_REQUEST_TIMEOUT": "PT90S",
    "PLATFORM_MODEL_RETRY_ATTEMPTS": "2",
    "PLATFORM_MODEL_RETRY_BACKOFF": "250ms",
    "PLATFORM_MODEL_MAXIMUM_RETRY_BACKOFF": "5s",
    "PLATFORM_BILLING_CURRENCY": "USD",
    "PLATFORM_BILLING_INPUT_RATE": "0",
    "PLATFORM_BILLING_OUTPUT_RATE": "0",
    "PLATFORM_KNOWLEDGE_EMBEDDING_MODE": "disabled",
    "PLATFORM_KNOWLEDGE_EMBEDDING_MODEL": "text-embedding-3-small",
    "PLATFORM_KNOWLEDGE_EMBEDDING_ENDPOINT": "https://api.openai.com/v1/embeddings",
    "PLATFORM_KNOWLEDGE_SCAN_MODE": "disabled",
    "PLATFORM_KNOWLEDGE_SCAN_SOCKET": "/run/clamav/clamd.ctl",
    "PLATFORM_KNOWLEDGE_SCAN_TIMEOUT": "10s",
    "PLATFORM_KNOWLEDGE_SCAN_CONCURRENCY": "4",
    "PLATFORM_KNOWLEDGE_SCAN_MAXIMUM_SIGNATURE_AGE": "72h",
    "PLATFORM_KNOWLEDGE_PARSER_SOCKET": "",
    "PLATFORM_KNOWLEDGE_PARSER_TIMEOUT": "15s",
    "PLATFORM_KNOWLEDGE_PARSER_CONCURRENCY": "2",
    "PLATFORM_KNOWLEDGE_PARSER_HEAP_MB": "192",
    "PLATFORM_TOOL_ALLOWED_HOSTS": "",
    "PLATFORM_DATABASE_POOL_SIZE": "24",
    "PLATFORM_WORKER_HEARTBEAT_INTERVAL": "PT10S",
    "PLATFORM_WORKER_STALE_THRESHOLD": "PT30S",
    "PLATFORM_METRICS_REFRESH_INTERVAL": "PT15S",
    "PLATFORM_WORKER_HEARTBEAT_RETENTION": "PT1H",
    "PLATFORM_RUNTIME_MAXIMUM_PARALLEL_RUNS": "8",
    "PLATFORM_RUNTIME_WORKER_ENABLED": "true",
}

DOMAIN_CHECKS = {
    "compute": "计算规格、节点冗余与计划峰值余量",
    "database": "PostgreSQL 版本、pgvector、TLS、连接预算、WAL/PITR 与恢复演练",
    "storage": "数据库、备份、日志与解析临时卷容量及增长余量",
    "network": "TLS、入口 CIDR、默认拒绝出站白名单、DNS、NTP 与时钟偏差",
    "modelEndpoints": "云端与本地模型端点、模型清单、限流、预算、费率和语料授权",
    "identityProvider": "OIDC 发行方、受众、JWKS 轮换、签名撤权通道与传播预算",
    "monitoring": "Prometheus 抓取、直方图桶、保留期与 Alertmanager 值班参数",
    "keyManagement": "KMS/HSM 硬件密钥、双人控制、审计、轮换与透明度策略",
    "offsiteStorage": "异地对象存储、跨区域复制、对象锁、保留期与批准 RPO/RTO",
    "secrets": "秘密绑定名称、注入方式、轮换周期与无明文泄露检查",
}


def add(blockers, code, field):
    blockers.append({"code": code, "field": field})


def safe_text(value, pattern=SAFE_LABEL, maximum=128):
    return isinstance(value, str) and 1 <= len(value) <= maximum and bool(pattern.fullmatch(value))


def safe_person(value):
    return (isinstance(value, str) and 1 <= len(value) <= 128
            and value == value.strip() and value.isprintable()
            and "`" not in value and "<" not in value and ">" not in value)


def finite_number(value):
    return (isinstance(value, (int, float)) and not isinstance(value, bool)
            and math.isfinite(value))


def integer(value):
    return isinstance(value, int) and not isinstance(value, bool)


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


def parse_version(value, parts):
    if not isinstance(value, str) or len(value) > 32:
        return None
    match = re.fullmatch(r"(\d{1,3})\.(\d{1,3})(?:\.(\d{1,3}))?", value)
    if not match:
        return None
    numbers = [int(match.group(1)), int(match.group(2)),
               int(match.group(3)) if match.group(3) is not None else 0]
    return tuple(numbers[:parts])


def parse_duration_ms(value):
    if not isinstance(value, str) or len(value) > 32:
        return None
    value = value.strip()
    match = re.fullmatch(r"(\d{1,9})(ms|s|m|h)", value)
    if match:
        factor = {"ms": 1, "s": 1000, "m": 60_000, "h": 3_600_000}[match.group(2)]
        return int(match.group(1)) * factor
    iso = re.fullmatch(r"PT(\d{1,6})([SMH])", value)
    if iso:
        factor = {"S": 1000, "M": 60_000, "H": 3_600_000}[iso.group(2)]
        return int(iso.group(1)) * factor
    return None


def parse_bucket_seconds(value):
    if not isinstance(value, str) or len(value) > 16:
        return None
    match = re.fullmatch(r"(\d{1,5})(ms|s|m)", value.strip())
    if not match:
        return None
    factor = {"ms": 0.001, "s": 1.0, "m": 60.0}[match.group(2)]
    return int(match.group(1)) * factor


def is_loopback_host(host):
    if not host:
        return True
    normalized = host.lower().strip("[]")
    if normalized == "localhost" or normalized.endswith(".localhost"):
        return True
    try:
        address = ipaddress.ip_address(normalized)
    except ValueError:
        return False
    return address.is_loopback or address.is_unspecified


def https_url(value, allow_path=True):
    if not isinstance(value, str) or not value or value != value.strip() or len(value) > 512:
        return False
    if any(character.isspace() or ord(character) < 32 for character in value):
        return False
    try:
        parsed = urllib.parse.urlsplit(value)
        port = parsed.port
    except ValueError:
        return False
    if parsed.scheme.lower() != "https" or not parsed.hostname:
        return False
    if parsed.username is not None or parsed.password is not None:
        return False
    if parsed.query or parsed.fragment or "*" in parsed.hostname:
        return False
    if port is not None and not (1 <= port <= 65535):
        return False
    if not allow_path and parsed.path not in ("", "/"):
        return False
    return not is_loopback_host(parsed.hostname)


def origin_url(value):
    if not isinstance(value, str) or not value or value != value.strip():
        return False
    try:
        parsed = urllib.parse.urlsplit(value)
        port = parsed.port
    except ValueError:
        return False
    if parsed.scheme.lower() != "https" or not parsed.hostname:
        return False
    if parsed.username is not None or parsed.password is not None:
        return False
    if parsed.query or parsed.fragment or parsed.path not in ("", "/"):
        return False
    if "*" in value or is_loopback_host(parsed.hostname):
        return False
    return port is None or 1 <= port <= 65535


def scan_manifest_for_secrets(value, blockers, path="manifest"):
    if isinstance(value, dict):
        for key, item in value.items():
            child = f"{path}.{key}"
            if isinstance(key, str) and key.lower() in SECRET_FIELD_NAMES:
                if item not in (None, "", False, [], {}):
                    add(blockers, "secret_value_in_manifest", child)
                continue
            scan_manifest_for_secrets(item, blockers, child)
    elif isinstance(value, list):
        for index, item in enumerate(value):
            scan_manifest_for_secrets(item, blockers, f"{path}[{index}]")
    elif isinstance(value, str):
        for pattern in SECRET_VALUE_PATTERNS:
            if pattern.search(value):
                add(blockers, "secret_like_value_in_manifest", path)
                return


def validate_metadata(document, blockers):
    if document.get("schemaVersion") != SCHEMA_VERSION:
        add(blockers, "unsupported_schema_version", "schemaVersion")
    if document.get("classification") != "target_environment":
        add(blockers, "classification_must_be_target_environment", "classification")
    if not safe_text(document.get("environmentLabel")):
        add(blockers, "invalid_environment_label", "environmentLabel")
    if not safe_text(document.get("configVersion")):
        add(blockers, "invalid_config_version", "configVersion")
    revision = document.get("revision")
    if not isinstance(revision, str) or not re.fullmatch(r"[0-9a-f]{40}", revision):
        add(blockers, "invalid_revision", "revision")
    if parse_utc(document.get("capturedAt")) is None:
        add(blockers, "invalid_captured_at", "capturedAt")
    for field in REQUIRED_REVIEWERS:
        if not safe_person(document.get(field)):
            add(blockers, f"invalid_{field}", field)
    if (safe_person(document.get("owner")) and safe_person(document.get("reviewer"))
            and document.get("owner") == document.get("reviewer")):
        add(blockers, "owner_and_reviewer_must_differ", "reviewer")


def validate_compute(compute, blockers):
    if not isinstance(compute, dict):
        add(blockers, "missing_compute", "compute")
        return
    if compute.get("architecture") not in ("x86_64", "arm64"):
        add(blockers, "unsupported_architecture", "compute.architecture")
    for role in ("api", "worker"):
        node = compute.get(role)
        field = f"compute.{role}"
        if not isinstance(node, dict):
            add(blockers, "missing_compute_role", field)
            continue
        if not integer(node.get("nodes")) or not (2 <= node.get("nodes") <= 64):
            add(blockers, "insufficient_node_redundancy", field + ".nodes")
        if not integer(node.get("vcpuPerNode")) or node.get("vcpuPerNode") < 2:
            add(blockers, "insufficient_vcpu", field + ".vcpuPerNode")
        if not integer(node.get("memoryMiBPerNode")) or node.get("memoryMiBPerNode") < 2048:
            add(blockers, "insufficient_memory", field + ".memoryMiBPerNode")
        for metric, limit in (("plannedPeakCpuPercent", 70), ("plannedPeakMemoryPercent", 75)):
            value = node.get(metric)
            if not finite_number(value) or not (0 < value <= limit):
                add(blockers, "insufficient_capacity_headroom", f"{field}.{metric}")
    runtime = compute.get("runtime")
    if not isinstance(runtime, dict):
        add(blockers, "missing_runtime_parameters", "compute.runtime")
        return
    if not integer(runtime.get("maximumParallelRuns")) or not (1 <= runtime.get("maximumParallelRuns") <= 256):
        add(blockers, "invalid_parallel_runs", "compute.runtime.maximumParallelRuns")
    if not integer(runtime.get("parserConcurrency")) or not (1 <= runtime.get("parserConcurrency") <= 8):
        add(blockers, "invalid_parser_concurrency", "compute.runtime.parserConcurrency")
    if not integer(runtime.get("parserHeapMb")) or not (64 <= runtime.get("parserHeapMb") <= 512):
        add(blockers, "invalid_parser_heap", "compute.runtime.parserHeapMb")
    if not integer(runtime.get("scanConcurrency")) or not (1 <= runtime.get("scanConcurrency") <= 32):
        add(blockers, "invalid_scan_concurrency", "compute.runtime.scanConcurrency")
    for field, minimum, maximum in (("parserTimeout", 100, 120_000), ("scanTimeout", 1, 120_000)):
        value = parse_duration_ms(runtime.get(field))
        if value is None or not (minimum <= value <= maximum):
            add(blockers, "invalid_runtime_timeout", f"compute.runtime.{field}")
    if parse_duration_ms(runtime.get("workerPollInterval")) is None:
        add(blockers, "invalid_worker_poll_interval", "compute.runtime.workerPollInterval")


def validate_database(database, compute, blocked, blockers):
    if not isinstance(database, dict):
        add(blockers, "missing_database", "database")
        return
    if database.get("engine") != "postgresql":
        add(blockers, "unsupported_database_engine", "database.engine")
    version = parse_version(database.get("version"), 2)
    if version is None or version < (18, 6):
        add(blockers, "unsupported_database_version", "database.version")
    pgvector = parse_version(database.get("pgvectorVersion"), 3)
    if pgvector is None or pgvector < (0, 8, 4):
        add(blockers, "unsupported_pgvector_version", "database.pgvectorVersion")
    for field in ("tlsRequired", "walArchiveEnabled", "pitrEnabled", "encryptedBackups"):
        if database.get(field) is not True:
            add(blockers, "database_protection_missing", f"database.{field}")
    if not integer(database.get("backupRetentionDays")) or not (7 <= database.get("backupRetentionDays") <= 3650):
        add(blockers, "invalid_backup_retention", "database.backupRetentionDays")
    maximum_connections = database.get("maximumConnections")
    api_pool = database.get("apiPoolSize")
    worker_pool = database.get("workerPoolSize")
    for field, value in (("apiPoolSize", api_pool), ("workerPoolSize", worker_pool)):
        if not integer(value) or not (4 <= value <= 1024):
            add(blockers, "invalid_database_pool_size", f"database.{field}")
    if integer(maximum_connections) and maximum_connections < 1:
        add(blockers, "invalid_maximum_connections", "database.maximumConnections")
    if not blocked.get("compute") and not blocked.get("database"):
        try:
            api_nodes = compute["api"]["nodes"]
            worker_nodes = compute["worker"]["nodes"]
            required = api_nodes * api_pool + worker_nodes * worker_pool + 20
            if required > maximum_connections:
                add(blockers, "database_connection_budget_exceeded", "database.maximumConnections")
        except (KeyError, TypeError):
            pass


def validate_restore_drill(drill, offsite, blockers, field, captured_at):
    if not isinstance(drill, dict):
        add(blockers, "invalid_restore_drill", field)
        return
    occurred = parse_utc(drill.get("occurredAt"))
    if occurred is None:
        add(blockers, "invalid_restore_drill_time", field + ".occurredAt")
    elif captured_at is not None and (occurred > captured_at
                                      or (captured_at - occurred).days > 180):
        add(blockers, "stale_or_future_restore_drill", field + ".occurredAt")
    for key in ("walArchiveContinuous", "revocationPreserved", "decisionsReconciled"):
        if drill.get(key) is not True:
            add(blockers, "restore_drill_assertion_missing", f"{field}.{key}")
    approved_rpo = offsite.get("approvedRpoSeconds")
    approved_rto = offsite.get("approvedRtoSeconds")
    for key, approved in (("observedRpoSeconds", approved_rpo), ("observedRtoSeconds", approved_rto)):
        value = drill.get(key)
        if not finite_number(value) or value < 0:
            add(blockers, "invalid_restore_drill_measurement", f"{field}.{key}")
        elif finite_number(approved) and value > approved:
            add(blockers, "restore_drill_exceeds_approved_bound", f"{field}.{key}")


def validate_storage(storage, blockers):
    if not isinstance(storage, dict) or not isinstance(storage.get("volumes"), dict):
        add(blockers, "missing_storage", "storage")
        return
    volumes = storage["volumes"]
    minimums = {"database": 100, "backup": 200, "logs": 20, "parserTemp": 20}
    for name, minimum_size in minimums.items():
        volume = volumes.get(name)
        field = f"storage.volumes.{name}"
        if not isinstance(volume, dict):
            add(blockers, "missing_storage_volume", field)
            continue
        size = volume.get("sizeGiB")
        free = volume.get("freeGiB")
        if not finite_number(size) or size < minimum_size:
            add(blockers, "insufficient_volume_size", field + ".sizeGiB")
        if not finite_number(free) or not finite_number(size) or free < 0 or free > size:
            add(blockers, "invalid_free_space", field + ".freeGiB")
        elif free / size < 0.2:
            add(blockers, "insufficient_free_space", field + ".freeGiB")
        if name == "database" and finite_number(free):
            growth = volume.get("dailyGrowthGiB")
            if not finite_number(growth) or growth <= 0:
                add(blockers, "invalid_daily_growth", field + ".dailyGrowthGiB")
            elif free / growth < 90:
                add(blockers, "projected_fill_within_90_days", field + ".dailyGrowthGiB")
        if name == "backup" and finite_number(volume.get("minimumRetentionDays")):
            if volume["minimumRetentionDays"] < 7:
                add(blockers, "backup_retention_too_short", field + ".minimumRetentionDays")


def validate_network(network, blockers):
    if not isinstance(network, dict):
        add(blockers, "missing_network", "network")
        return
    if network.get("denyByDefault") is not True:
        add(blockers, "egress_not_deny_by_default", "network.denyByDefault")
    if network.get("tlsMinimumVersion") not in ("1.2", "1.3"):
        add(blockers, "weak_tls_minimum", "network.tlsMinimumVersion")
    for field in ("dnsResolvable", "ntpSynchronized"):
        if network.get(field) is not True:
            add(blockers, "network_control_missing", f"network.{field}")
    skew = network.get("maxClockSkewSeconds")
    if not finite_number(skew) or not (0 <= skew <= 30):
        add(blockers, "excessive_clock_skew", "network.maxClockSkewSeconds")
    ingress = network.get("apiIngress")
    if not isinstance(ingress, dict) or ingress.get("httpsOnly") is not True:
        add(blockers, "api_ingress_not_https_only", "network.apiIngress")
    else:
        cidrs = ingress.get("allowedSourceCidrs")
        if not isinstance(cidrs, list) or not cidrs or len(cidrs) > 32:
            add(blockers, "missing_ingress_cidrs", "network.apiIngress.allowedSourceCidrs")
        else:
            for raw in cidrs:
                try:
                    parsed = ipaddress.ip_network(raw, strict=False)
                except (ValueError, TypeError):
                    add(blockers, "invalid_ingress_cidr", "network.apiIngress.allowedSourceCidrs")
                    continue
                if parsed.prefixlen == 0:
                    add(blockers, "ingress_cidr_too_broad", "network.apiIngress.allowedSourceCidrs")
    egress = network.get("egress")
    if not isinstance(egress, list) or not egress or len(egress) > 64:
        add(blockers, "missing_egress_allowlist", "network.egress")
        return
    purposes = set()
    for index, rule in enumerate(egress):
        field = f"network.egress[{index}]"
        if not isinstance(rule, dict):
            add(blockers, "invalid_egress_rule", field)
            continue
        host = rule.get("host")
        if not isinstance(host, str) or not host or "*" in host or host != host.strip():
            add(blockers, "wildcard_or_invalid_egress_host", field + ".host")
        port = rule.get("port")
        if not integer(port) or not (1 <= port <= 65535):
            add(blockers, "invalid_egress_port", field + ".port")
        if rule.get("protocol") not in ("https", "tcp"):
            add(blockers, "invalid_egress_protocol", field + ".protocol")
        purpose = rule.get("purpose")
        if not safe_text(purpose, SAFE_PORT_NAME, 64):
            add(blockers, "invalid_egress_purpose", field + ".purpose")
        elif isinstance(host, str) and host:
            purposes.add(purpose)
    for required in ("model", "identity", "monitoring", "kms", "offsite"):
        if required not in purposes:
            add(blockers, "missing_egress_destination", f"network.egress.{required}")


def validate_model_endpoints(models, blockers):
    if not isinstance(models, dict):
        add(blockers, "missing_model_endpoints", "modelEndpoints")
        return
    currency = models.get("billingCurrency")
    if not isinstance(currency, str) or not re.fullmatch(r"[A-Z]{3}", currency):
        add(blockers, "invalid_billing_currency", "modelEndpoints.billingCurrency")
    corpus = models.get("corpus")
    if not isinstance(corpus, dict) or corpus.get("approved") is not True:
        add(blockers, "corpus_not_approved", "modelEndpoints.corpus")
    else:
        for field in ("approvalReference", "snapshotId"):
            if not safe_text(corpus.get(field)):
                add(blockers, "invalid_corpus_metadata", f"modelEndpoints.corpus.{field}")
        if parse_utc(corpus.get("authorizedAt")) is None:
            add(blockers, "invalid_corpus_authorization_time", "modelEndpoints.corpus.authorizedAt")
    providers = models.get("providers")
    if not isinstance(providers, list) or not providers or len(providers) > 16:
        add(blockers, "missing_model_providers", "modelEndpoints.providers")
        return
    by_name = {}
    for index, provider in enumerate(providers):
        field = f"modelEndpoints.providers[{index}]"
        if not isinstance(provider, dict):
            add(blockers, "invalid_model_provider", field)
            continue
        name = provider.get("name")
        if name not in ("deepseek", "ollama", "openai"):
            add(blockers, "unsupported_model_provider", field + ".name")
        elif name in by_name:
            add(blockers, "duplicate_model_provider", field + ".name")
        else:
            by_name[name] = provider
        if not https_url(provider.get("baseUrl")):
            add(blockers, "model_endpoint_not_https_non_loopback", field + ".baseUrl")
        models_list = provider.get("models")
        if (not isinstance(models_list, list) or not models_list or len(models_list) > 64
                or any(not safe_text(model, SAFE_MODEL, 160) for model in models_list)
                or len(set(models_list)) != len(models_list)):
            add(blockers, "invalid_model_list", field + ".models")
            models_list = []
        default_model = provider.get("defaultModel")
        if default_model not in models_list:
            add(blockers, "default_model_not_allowed", field + ".defaultModel")
        fallback = provider.get("fallbackModel")
        if fallback is not None and fallback not in models_list:
            add(blockers, "fallback_model_not_allowed", field + ".fallbackModel")
        if name == "ollama":
            if any(model.lower().endswith((":cloud", "-cloud")) for model in models_list):
                add(blockers, "cloud_ollama_model_forbidden", field + ".models")
            if provider.get("dataEgressApproved") is True:
                add(blockers, "local_ollama_must_not_require_egress", field + ".dataEgressApproved")
        elif name in ("deepseek", "openai"):
            if provider.get("dataEgressApproved") is not True:
                add(blockers, "cloud_egress_not_approved", field + ".dataEgressApproved")
        for key, minimum, maximum in (
                ("contextWindowTokens", 8192, 10_000_000),
                ("maxConcurrentRequests", 1, 1024),
                ("requestsPerMinute", 1, 1_000_000),
                ("tokensPerMinute", 1, 1_000_000_000),
                ("dailyTokenBudget", 1, 10_000_000_000),
                ("retryAttempts", 0, 3),
                ("retryBackoffMs", 1, 10_000),
                ("maximumRetryBackoffMs", 1, 30_000),
                ("requestTimeoutSeconds", 5, 600)):
            value = provider.get(key)
            if not integer(value) or not (minimum <= value <= maximum):
                add(blockers, "invalid_model_parameter", f"{field}.{key}")
        if (integer(provider.get("retryBackoffMs")) and integer(provider.get("maximumRetryBackoffMs"))
                and provider["maximumRetryBackoffMs"] < provider["retryBackoffMs"]):
            add(blockers, "invalid_model_backoff", field + ".maximumRetryBackoffMs")
        input_rate = provider.get("inputRateMicrounitsPerMillion")
        output_rate = provider.get("outputRateMicrounitsPerMillion")
        if not integer(input_rate) or input_rate < 0 or not integer(output_rate) or output_rate < 0:
            add(blockers, "invalid_model_billing_rate", field)
        elif name in ("deepseek", "openai") and not (input_rate > 0 and output_rate > 0):
            add(blockers, "cloud_model_requires_positive_rates", field)
        elif name == "ollama" and input_rate == 0 and output_rate == 0:
            if provider.get("zeroPriceConfirmed") is not True:
                add(blockers, "zero_price_not_confirmed", field + ".zeroPriceConfirmed")
    if "deepseek" not in by_name:
        add(blockers, "missing_deepseek_provider", "modelEndpoints.providers")
    if "ollama" not in by_name:
        add(blockers, "missing_ollama_provider", "modelEndpoints.providers")


def validate_identity_provider(idp, blockers):
    if not isinstance(idp, dict):
        add(blockers, "missing_identity_provider", "identityProvider")
        return
    if not https_url(idp.get("issuerUri")):
        add(blockers, "idp_issuer_not_https_non_loopback", "identityProvider.issuerUri")
    if not safe_text(idp.get("audience")):
        add(blockers, "missing_idp_audience", "identityProvider.audience")
    lifetime = idp.get("tokenLifetimeSeconds")
    if not integer(lifetime) or not (60 <= lifetime <= 3600):
        add(blockers, "invalid_token_lifetime", "identityProvider.tokenLifetimeSeconds")
    rotation = idp.get("jwksRotationDays")
    if not finite_number(rotation) or not (1 <= rotation <= 30):
        add(blockers, "invalid_jwks_rotation", "identityProvider.jwksRotationDays")
    if idp.get("revocationProtocol") != "signed_webhook":
        add(blockers, "unsupported_revocation_protocol", "identityProvider.revocationProtocol")
    if idp.get("webhookPath") != "/api/v1/integrations/idp/revocation-events":
        add(blockers, "invalid_webhook_path", "identityProvider.webhookPath")
    if idp.get("signatureAlgorithm") != "HMAC-SHA256":
        add(blockers, "invalid_revocation_signature", "identityProvider.signatureAlgorithm")
    for field in ("activeKeyId", "previousKeyId"):
        if not safe_text(idp.get(field)):
            add(blockers, "missing_idp_key_id", f"identityProvider.{field}")
    if idp.get("activeKeyId") == idp.get("previousKeyId"):
        add(blockers, "idp_key_ids_must_differ", "identityProvider.previousKeyId")
    budget = idp.get("propagationBudgetSeconds")
    if not finite_number(budget) or not (1 <= budget <= 60):
        add(blockers, "invalid_propagation_budget", "identityProvider.propagationBudgetSeconds")
    observed = idp.get("observedPropagationSeconds")
    if observed is not None:
        if not finite_number(observed) or observed < 0:
            add(blockers, "invalid_observed_propagation", "identityProvider.observedPropagationSeconds")
        elif finite_number(budget) and observed > budget:
            add(blockers, "propagation_exceeds_budget", "identityProvider.observedPropagationSeconds")
    skew = idp.get("maxClockSkewSeconds")
    if not finite_number(skew) or not (0 <= skew <= 30):
        add(blockers, "excessive_idp_clock_skew", "identityProvider.maxClockSkewSeconds")
    for field in ("testIdentitiesProvisioned", "approvalSeparationVerified"):
        if idp.get(field) is not True:
            add(blockers, "idp_control_missing", f"identityProvider.{field}")


def validate_monitoring(monitoring, blockers):
    if not isinstance(monitoring, dict):
        add(blockers, "missing_monitoring", "monitoring")
        return
    prometheus = monitoring.get("prometheus")
    if not isinstance(prometheus, dict):
        add(blockers, "missing_prometheus", "monitoring.prometheus")
    else:
        if not https_url(prometheus.get("baseUrl"), allow_path=False):
            add(blockers, "prometheus_url_not_https_root", "monitoring.prometheus.baseUrl")
        scrape = prometheus.get("scrapeIntervalSeconds")
        if not integer(scrape) or not (5 <= scrape <= 30):
            add(blockers, "invalid_scrape_interval", "monitoring.prometheus.scrapeIntervalSeconds")
        retention = prometheus.get("retentionDays")
        if not integer(retention) or not (15 <= retention <= 3650):
            add(blockers, "insufficient_metrics_retention", "monitoring.prometheus.retentionDays")
        if not safe_text(prometheus.get("metricsScope")):
            add(blockers, "missing_metrics_scope", "monitoring.prometheus.metricsScope")
        if prometheus.get("tokenDelivery") not in ("mounted_file", "secret_manager_agent"):
            add(blockers, "insecure_metrics_token_delivery", "monitoring.prometheus.tokenDelivery")
        if prometheus.get("histogramBucketsEnabled") is not True:
            add(blockers, "latency_histograms_disabled", "monitoring.prometheus.histogramBucketsEnabled")
        buckets = prometheus.get("histogramBuckets")
        required = {"http": 10.0, "model": 60.0, "parser": 15.0, "scanner": 8.0}
        if not isinstance(buckets, dict):
            add(blockers, "missing_histogram_buckets", "monitoring.prometheus.histogramBuckets")
        else:
            for timer, minimum_maximum in required.items():
                entries = buckets.get(timer)
                field = f"monitoring.prometheus.histogramBuckets.{timer}"
                if not isinstance(entries, list) or not (2 <= len(entries) <= 32):
                    add(blockers, "invalid_histogram_buckets", field)
                    continue
                seconds = [parse_bucket_seconds(entry) for entry in entries]
                if any(value is None or not (0 < value <= 300) for value in seconds):
                    add(blockers, "invalid_histogram_buckets", field)
                elif any(later <= earlier for earlier, later in zip(seconds, seconds[1:])):
                    add(blockers, "histogram_buckets_not_ascending", field)
                elif seconds[-1] < minimum_maximum:
                    add(blockers, "histogram_buckets_too_narrow", field)
    alertmanager = monitoring.get("alertmanager")
    if not isinstance(alertmanager, dict):
        add(blockers, "missing_alertmanager", "monitoring.alertmanager")
    else:
        if not https_url(alertmanager.get("baseUrl"), allow_path=False):
            add(blockers, "alertmanager_url_not_https_root", "monitoring.alertmanager.baseUrl")
        for field in ("receivers", "ruleFiles"):
            values = alertmanager.get(field)
            if (not isinstance(values, list) or not values or len(values) > 32
                    or any(not safe_text(item, SAFE_LABEL, 128) for item in values)):
                add(blockers, "invalid_alertmanager_configuration", f"monitoring.alertmanager.{field}")
        for field in ("onCallRotation", "deduplicationPolicy", "silencePolicy", "escalationPolicy"):
            if not safe_text(alertmanager.get(field), SAFE_LABEL, 128):
                add(blockers, "missing_oncall_governance", f"monitoring.alertmanager.{field}")


def validate_key_management(kms, blockers):
    if not isinstance(kms, dict):
        add(blockers, "missing_key_management", "keyManagement")
        return
    for field in ("provider", "keyReference", "backupEncryptionKeyReference"):
        if not safe_text(kms.get(field)):
            add(blockers, "invalid_kms_reference", f"keyManagement.{field}")
    for field in ("hardwareBacked", "dualControl", "auditLogging"):
        if kms.get(field) is not True:
            add(blockers, "kms_control_missing", f"keyManagement.{field}")
    if kms.get("signingAlgorithm") not in ("ECDSA_P256_SHA256", "RSA_PSS_SHA256", "ED25519"):
        add(blockers, "weak_signing_algorithm", "keyManagement.signingAlgorithm")
    rotation = kms.get("keyRotationDays")
    if not finite_number(rotation) or not (1 <= rotation <= 90):
        add(blockers, "invalid_kms_rotation", "keyManagement.keyRotationDays")
    transparency = kms.get("transparency")
    if not isinstance(transparency, dict) or transparency.get("mode") not in ("rekor", "approved_offline"):
        add(blockers, "missing_transparency_policy", "keyManagement.transparency")
    elif transparency.get("mode") == "rekor":
        if not https_url(transparency.get("logUrl")):
            add(blockers, "invalid_transparency_log_url", "keyManagement.transparency.logUrl")
    else:
        if not safe_text(transparency.get("offlinePolicyApproval")):
            add(blockers, "missing_offline_policy_approval", "keyManagement.transparency.offlinePolicyApproval")


def validate_offsite_storage(storage, captured_at, blockers):
    if not isinstance(storage, dict):
        add(blockers, "missing_offsite_storage", "offsiteStorage")
        return
    if not safe_text(storage.get("provider")):
        add(blockers, "invalid_offsite_provider", "offsiteStorage.provider")
    if not https_url(storage.get("endpoint")):
        add(blockers, "offsite_endpoint_not_https_non_loopback", "offsiteStorage.endpoint")
    for field in ("region", "primaryRegion", "bucket"):
        if not safe_text(storage.get(field)):
            add(blockers, "invalid_offsite_parameter", f"offsiteStorage.{field}")
    if storage.get("region") == storage.get("primaryRegion"):
        add(blockers, "offsite_region_must_differ", "offsiteStorage.region")
    for field in ("versioning", "crossRegionReplication", "objectLockEnabled"):
        if storage.get(field) is not True:
            add(blockers, "offsite_protection_missing", f"offsiteStorage.{field}")
    if storage.get("objectLockMode") not in ("COMPLIANCE", "GOVERNANCE"):
        add(blockers, "invalid_object_lock_mode", "offsiteStorage.objectLockMode")
    retention = storage.get("retentionDays")
    if not integer(retention) or not (7 <= retention <= 3650):
        add(blockers, "insufficient_object_lock_retention", "offsiteStorage.retentionDays")
    if storage.get("encryption") not in ("SSE-KMS", "KMS", "customer-managed"):
        add(blockers, "weak_offsite_encryption", "offsiteStorage.encryption")
    rpo = storage.get("approvedRpoSeconds")
    rto = storage.get("approvedRtoSeconds")
    if not finite_number(rpo) or rpo <= 0:
        add(blockers, "invalid_approved_rpo", "offsiteStorage.approvedRpoSeconds")
    if not finite_number(rto) or rto <= 0:
        add(blockers, "invalid_approved_rto", "offsiteStorage.approvedRtoSeconds")
    drill = storage.get("restoreDrill")
    if drill is not None:
        validate_restore_drill(drill, storage, blockers, "offsiteStorage.restoreDrill", captured_at)


def validate_secrets(secrets, captured_at, blockers):
    if not isinstance(secrets, dict) or not isinstance(secrets.get("bindings"), list):
        add(blockers, "missing_secret_bindings", "secrets")
        return
    bindings = secrets["bindings"]
    if len(bindings) > 128:
        add(blockers, "too_many_secret_bindings", "secrets.bindings")
        return
    seen = {}
    for index, binding in enumerate(bindings):
        field = f"secrets.bindings[{index}]"
        if not isinstance(binding, dict):
            add(blockers, "invalid_secret_binding", field)
            continue
        name = binding.get("name")
        if not isinstance(name, str) or not re.fullmatch(r"[a-z][a-z0-9-]{1,63}", name):
            add(blockers, "invalid_secret_name", field + ".name")
            continue
        if name in seen:
            add(blockers, "duplicate_secret_binding", field + ".name")
            continue
        seen[name] = binding
        if binding.get("delivery") not in ALLOWED_DELIVERIES:
            add(blockers, "unsafe_secret_delivery", field + ".delivery")
        if binding.get("present") is not True:
            add(blockers, "secret_not_injected", field + ".present")
        if not safe_person(binding.get("owner")):
            add(blockers, "invalid_secret_owner", field + ".owner")
        rotation = binding.get("rotationDays")
        if not finite_number(rotation) or not (1 <= rotation <= 90):
            add(blockers, "invalid_secret_rotation", field + ".rotationDays")
        rotated = parse_utc(binding.get("rotatedAt"))
        if rotated is None:
            add(blockers, "invalid_secret_rotation_time", field + ".rotatedAt")
        elif captured_at is not None:
            if rotated > captured_at:
                add(blockers, "future_secret_rotation", field + ".rotatedAt")
            elif finite_number(rotation) and (captured_at - rotated).total_seconds() > rotation * 86400:
                add(blockers, "expired_secret_rotation", field + ".rotatedAt")
        if binding.get("delivery") == "runtime_env":
            keys = binding.get("envKeys")
            if (not isinstance(keys, list) or not keys or len(keys) > 8
                    or any(not isinstance(key, str) or not SAFE_ENV_KEY.fullmatch(key) for key in keys)
                    or len(set(keys)) != len(keys)):
                add(blockers, "invalid_secret_env_keys", field + ".envKeys")
        if binding.get("delivery") == "mounted_file":
            if binding.get("fileMode") not in ALLOWED_FILE_MODES:
                add(blockers, "insecure_secret_file_mode", field + ".fileMode")
        if binding.get("delivery") == "secret_manager_agent":
            if not safe_text(binding.get("provider")):
                add(blockers, "missing_secret_provider", field + ".provider")
    for name, (delivery, env_keys) in REQUIRED_SECRETS.items():
        binding = seen.get(name)
        if binding is None:
            add(blockers, "missing_required_secret_binding", f"secrets.bindings.{name}")
            continue
        if binding.get("delivery") != delivery:
            add(blockers, "secret_delivery_mismatch", f"secrets.bindings.{name}.delivery")
        if delivery == "runtime_env":
            declared = binding.get("envKeys")
            if not isinstance(declared, list) or not set(env_keys).issubset(declared):
                add(blockers, "secret_env_mapping_mismatch", f"secrets.bindings.{name}.envKeys")


def validate_manifest(document):
    """Return ({blockers, warnings}, analysis) without ever echoing secret values."""
    blockers, warnings = [], []
    if not isinstance(document, dict):
        add(blockers, "manifest_must_be_object", "manifest")
        return blockers, warnings, {}
    scan_manifest_for_secrets(document, blockers)
    validate_metadata(document, blockers)
    captured_at = parse_utc(document.get("capturedAt"))
    blocked = {}
    for domain in REQUIRED_DOMAINS:
        if domain not in document:
            add(blockers, "missing_domain", domain)
            blocked[domain] = True
    if not blocked.get("compute"):
        validate_compute(document.get("compute"), blockers)
    if not blocked.get("database"):
        validate_database(document.get("database"), document.get("compute") or {}, blocked, blockers)
    if not blocked.get("storage"):
        validate_storage(document.get("storage"), blockers)
    if not blocked.get("network"):
        validate_network(document.get("network"), blockers)
    if not blocked.get("modelEndpoints"):
        validate_model_endpoints(document.get("modelEndpoints"), blockers)
    if not blocked.get("identityProvider"):
        validate_identity_provider(document.get("identityProvider"), blockers)
    if not blocked.get("monitoring"):
        validate_monitoring(document.get("monitoring"), blockers)
    if not blocked.get("keyManagement"):
        validate_key_management(document.get("keyManagement"), blockers)
    if not blocked.get("offsiteStorage"):
        validate_offsite_storage(document.get("offsiteStorage"), captured_at, blockers)
    if isinstance(document.get("database"), dict) and document["database"].get("lastRestoreDrill") is not None:
        offsite = document.get("offsiteStorage") if isinstance(document.get("offsiteStorage"), dict) else {}
        validate_restore_drill(document["database"]["lastRestoreDrill"], offsite, blockers,
                               "database.lastRestoreDrill", captured_at)
    if not blocked.get("secrets"):
        validate_secrets(document.get("secrets"), captured_at, blockers)
    if isinstance(document.get("offsiteStorage"), dict) and document["offsiteStorage"].get("restoreDrill") is None:
        warnings.append({"code": "restore_drill_not_recorded", "field": "offsiteStorage.restoreDrill"})
    if isinstance(document.get("identityProvider"), dict) and document["identityProvider"].get(
            "observedPropagationSeconds") is None:
        warnings.append({"code": "propagation_not_measured", "field": "identityProvider.observedPropagationSeconds"})
    return blockers, warnings, {"capturedAt": captured_at}


def build_deployment_plan(document):
    compute = document.get("compute", {})
    database = document.get("database", {})
    runtime = compute.get("runtime", {})
    models = document.get("modelEndpoints", {})
    providers = {item.get("name"): item for item in models.get("providers", []) if isinstance(item, dict)}
    cloud = providers.get("deepseek", {})
    api_nodes = compute.get("api", {}).get("nodes", 0)
    worker_nodes = compute.get("worker", {}).get("nodes", 0)
    api_pool = database.get("apiPoolSize", 0)
    worker_pool = database.get("workerPoolSize", 0)
    required = api_nodes * api_pool + worker_nodes * worker_pool + 20
    available = database.get("maximumConnections", 0)
    rates = ";".join(
        f"{provider.get('defaultModel')}={provider.get('inputRateMicrounitsPerMillion')}/"
        f"{provider.get('outputRateMicrounitsPerMillion')}"
        for name, provider in sorted(providers.items()) if name in ("deepseek", "openai")
        and provider.get("inputRateMicrounitsPerMillion", 0) > 0
    )
    common_env = {
        "PLATFORM_ENVIRONMENT": "production",
        "PLATFORM_SECURITY_MODE": "jwt",
        "PLATFORM_SECURITY_ISSUER_URI": document.get("identityProvider", {}).get("issuerUri", ""),
        "PLATFORM_SECURITY_AUDIENCE": document.get("identityProvider", {}).get("audience", ""),
        "PLATFORM_DATABASE_POOL_SIZE": str(api_pool),
        "PLATFORM_MODEL_MODE": "deepseek",
        "PLATFORM_MODEL_BASE_URL": cloud.get("baseUrl", ""),
        "PLATFORM_MODEL_NAME": cloud.get("defaultModel", ""),
        "PLATFORM_MODEL_FALLBACK_NAME": cloud.get("fallbackModel") or "",
        "PLATFORM_MODEL_ALLOWED_MODELS": ",".join(cloud.get("models", [])),
        "PLATFORM_MODEL_RETRY_ATTEMPTS": str(cloud.get("retryAttempts", "")),
        "PLATFORM_MODEL_RETRY_BACKOFF": f"{cloud.get('retryBackoffMs', 0)}ms",
        "PLATFORM_MODEL_MAXIMUM_RETRY_BACKOFF": f"{cloud.get('maximumRetryBackoffMs', 0)}ms",
        "PLATFORM_MODEL_REQUEST_TIMEOUT": f"PT{cloud.get('requestTimeoutSeconds', 0)}S",
        "PLATFORM_BILLING_CURRENCY": models.get("billingCurrency", ""),
        "PLATFORM_BILLING_MODEL_RATES": rates,
        "PLATFORM_KNOWLEDGE_SCAN_MODE": "clamd",
        "PLATFORM_KNOWLEDGE_PARSER_SOCKET": "/run/platform/parser.sock",
        "PLATFORM_KNOWLEDGE_PARSER_TIMEOUT": runtime.get("parserTimeout", ""),
        "PLATFORM_KNOWLEDGE_PARSER_CONCURRENCY": str(runtime.get("parserConcurrency", "")),
        "PLATFORM_KNOWLEDGE_PARSER_HEAP_MB": str(runtime.get("parserHeapMb", "")),
        "PLATFORM_KNOWLEDGE_SCAN_TIMEOUT": runtime.get("scanTimeout", ""),
        "PLATFORM_KNOWLEDGE_SCAN_CONCURRENCY": str(runtime.get("scanConcurrency", "")),
        "PLATFORM_RUNTIME_MAXIMUM_PARALLEL_RUNS": str(runtime.get("maximumParallelRuns", "")),
        "PLATFORM_WORKER_POLL_INTERVAL": runtime.get("workerPollInterval", ""),
        "PLATFORM_TOOL_ALLOWED_HOSTS": "",
    }
    api_env = dict(common_env)
    api_env["PLATFORM_RUNTIME_WORKER_ENABLED"] = "false"
    worker_env = dict(common_env)
    worker_env.update({
        "SPRING_MAIN_WEB_APPLICATION_TYPE": "none",
        "PLATFORM_DATABASE_POOL_SIZE": str(worker_pool),
        "PLATFORM_RUNTIME_WORKER_ENABLED": "true",
    })
    secret_bindings = []
    for binding in document.get("secrets", {}).get("bindings", []):
        if not isinstance(binding, dict):
            continue
        secret_bindings.append({
            "name": binding.get("name"),
            "delivery": binding.get("delivery"),
            "envKeys": binding.get("envKeys", []),
            "consumers": ["api", "worker"] if binding.get("delivery") == "runtime_env"
            else ["prometheus"] if binding.get("name") == "metrics-bearer-token"
            else ["backup-sidecar"],
            "valueIncluded": False,
        })
    return {
        "schemaVersion": SCHEMA_VERSION,
        "kind": "reference_deployment_plan",
        "productionReleaseAuthorized": False,
        "target": {
            "environmentLabel": document.get("environmentLabel"),
            "revision": document.get("revision"),
            "configVersion": document.get("configVersion"),
            "capturedAt": document.get("capturedAt"),
            "architecture": compute.get("architecture"),
        },
        "topology": {
            "api": {
                "replicas": api_nodes,
                "vcpuPerNode": compute.get("api", {}).get("vcpuPerNode"),
                "memoryMiBPerNode": compute.get("api", {}).get("memoryMiBPerNode"),
                "poolSizePerReplica": api_pool,
                "ingress": "https",
                "readinessPath": "/actuator/health/readiness",
                "metricsPath": "/actuator/prometheus",
                "workerEnabled": False,
            },
            "worker": {
                "replicas": worker_nodes,
                "vcpuPerNode": compute.get("worker", {}).get("vcpuPerNode"),
                "memoryMiBPerNode": compute.get("worker", {}).get("memoryMiBPerNode"),
                "poolSizePerReplica": worker_pool,
                "httpListener": False,
                "terminationGraceSeconds": 75,
                "maximumParallelRuns": runtime.get("maximumParallelRuns"),
            },
            "database": {
                "engine": database.get("engine"),
                "version": database.get("version"),
                "pgvectorVersion": database.get("pgvectorVersion"),
                "tlsRequired": database.get("tlsRequired"),
                "walArchiveEnabled": database.get("walArchiveEnabled"),
                "pitrEnabled": database.get("pitrEnabled"),
            },
            "parser": {
                "isolation": "dedicated container with unix socket, non-root, read-only rootfs, no network",
                "socket": "/run/platform/parser.sock",
                "concurrency": runtime.get("parserConcurrency"),
                "heapMb": runtime.get("parserHeapMb"),
                "timeout": runtime.get("parserTimeout"),
                "replicas": api_nodes,
            },
            "clamd": {
                "isolation": "dedicated container with unix socket, non-root, read-only signatures, no network",
                "socket": "/run/clamav/clamd.ctl",
                "concurrency": runtime.get("scanConcurrency"),
                "timeout": runtime.get("scanTimeout"),
                "replicas": api_nodes,
            },
            "observability": {
                "prometheus": document.get("monitoring", {}).get("prometheus", {}).get("baseUrl"),
                "scrapeIntervalSeconds": document.get("monitoring", {}).get("prometheus", {}).get(
                    "scrapeIntervalSeconds"),
                "recordingRules": 12,
                "alertRules": 30,
                "alertmanager": document.get("monitoring", {}).get("alertmanager", {}).get("baseUrl"),
            },
            "backup": {
                "walArchiveEnabled": database.get("walArchiveEnabled"),
                "offsiteEndpoint": document.get("offsiteStorage", {}).get("endpoint"),
                "offsiteRegion": document.get("offsiteStorage", {}).get("region"),
                "objectLockMode": document.get("offsiteStorage", {}).get("objectLockMode"),
                "retentionDays": document.get("offsiteStorage", {}).get("retentionDays"),
                "approvedRpoSeconds": document.get("offsiteStorage", {}).get("approvedRpoSeconds"),
                "approvedRtoSeconds": document.get("offsiteStorage", {}).get("approvedRtoSeconds"),
            },
        },
        "connectionBudget": {
            "apiConnections": api_nodes * api_pool,
            "workerConnections": worker_nodes * worker_pool,
            "reserve": 20,
            "required": required,
            "available": available,
            "headroom": available - required,
            "withinBudget": required <= available,
        },
        "environmentTemplate": {"api": api_env, "worker": worker_env},
        "modelEvaluationTopology": {
            name: {
                "baseUrl": provider.get("baseUrl"),
                "models": provider.get("models"),
                "defaultModel": provider.get("defaultModel"),
                "dataEgressApproved": provider.get("dataEgressApproved"),
            }
            for name, provider in sorted(providers.items())
        },
        "secretBindings": secret_bindings,
        "verificationQueue": [
            "P1: execute check_target_access.py against provisioned identities and record revocation propagation.",
            "P2: run authorized DeepSeek/Ollama comparison and reconcile per-request billing.",
            "P3/P4: run staged soak against these instances and wire Prometheus/Alertmanager escalation drills.",
            "P5/P6: execute cross-region restore, KMS signing, object lock and target kernel file-security drills.",
            "P7: capture startup rejection evidence for weak production config and secret-free log scan.",
            "P8: build immutable image, regenerate SBOM/licenses/Trivy, sign with approved KMS/HSM and aggregate RC2 evidence.",
        ],
    }


def load_private_env(path):
    candidate = Path(path)
    try:
        metadata = candidate.lstat()
    except OSError as error:
        raise ValueError("private_file_unreadable") from error
    if (not stat.S_ISREG(metadata.st_mode) or candidate.is_symlink()
            or metadata.st_mode & 0o077 or metadata.st_size > MAX_PRIVATE_FILE_BYTES):
        raise ValueError("private_file_insecure")
    try:
        text = candidate.read_text(encoding="utf-8")
    except (OSError, UnicodeError) as error:
        raise ValueError("private_file_unreadable") from error
    values = {}
    for line in text.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        if "=" not in stripped:
            raise ValueError("private_file_invalid_line")
        key, _, value = stripped.partition("=")
        key = key.strip()
        value = value.strip()
        if not SAFE_ENV_KEY.fullmatch(key) or key in values:
            raise ValueError("private_file_invalid_key")
        values[key] = value
    return values


def placeholder_secret(value):
    lowered = value.lower()
    if len(value) < 16:
        return True
    if any(marker in lowered for marker in PLACEHOLDER_MARKERS):
        return True
    if value.startswith("<") and value.endswith(">"):
        return True
    if lowered in ("replace-with-a-random-password", "replace-with-a-second-random-password",
                   "replace-with-a-third-random-password"):
        return True
    return False


def is_secret_env_key(key):
    return any(marker in key for marker in ("PASSWORD", "SECRET", "TOKEN", "API_KEY", "PRIVATE_KEY", "CREDENTIAL"))


def scan_logs_for_leaks(secret_values, log_paths):
    leaked = []
    scanned = 0
    for path in log_paths or []:
        candidate = Path(path)
        try:
            metadata = candidate.lstat()
        except OSError as error:
            raise ValueError("log_file_unreadable") from error
        if (not stat.S_ISREG(metadata.st_mode) or candidate.is_symlink()
                or metadata.st_size > MAX_LOG_BYTES):
            raise ValueError("log_file_invalid")
        try:
            content = candidate.read_bytes()
        except OSError as error:
            raise ValueError("log_file_unreadable") from error
        scanned += 1
        for key, value in secret_values.items():
            if len(value) >= 8 and value.encode("utf-8") in content and key not in leaked:
                leaked.append(key)
    return {"logFilesScanned": scanned, "leakedSecretKeys": sorted(leaked)}


def check_secret_injection(document, secret_file, log_paths, blockers):
    runtime_bindings = [
        binding for binding in document.get("secrets", {}).get("bindings", [])
        if isinstance(binding, dict) and binding.get("delivery") == "runtime_env"
    ]
    result = {
        "secretFileChecked": secret_file is not None,
        "runtimeBindings": len(runtime_bindings),
        "missingSecretKeys": [],
        "placeholderSecretKeys": [],
        "logFilesScanned": 0,
        "leakedSecretKeys": [],
        "valuesNeverEmitted": True,
    }
    if secret_file is None:
        return result
    try:
        values = load_private_env(secret_file)
    except ValueError as error:
        add(blockers, str(error), "secretFile")
        return result
    secret_values = {}
    for binding in runtime_bindings:
        for env_key in binding.get("envKeys") or []:
            if not isinstance(env_key, str) or not SAFE_ENV_KEY.fullmatch(env_key):
                continue
            value = values.get(env_key)
            if value is None or value == "":
                result["missingSecretKeys"].append(env_key)
                add(blockers, "missing_injected_secret", f"secretFile.{env_key}")
            elif placeholder_secret(value):
                result["placeholderSecretKeys"].append(env_key)
                add(blockers, "placeholder_secret_value", f"secretFile.{env_key}")
            else:
                secret_values[env_key] = value
    if log_paths:
        try:
            scan = scan_logs_for_leaks(secret_values, log_paths)
        except ValueError as error:
            add(blockers, str(error), "logFile")
            return result
        result["logFilesScanned"] = scan["logFilesScanned"]
        result["leakedSecretKeys"] = scan["leakedSecretKeys"]
        for key in scan["leakedSecretKeys"]:
            add(blockers, "secret_leaked_in_log", f"logFile.{key}")
    return result


def parse_model_rates(text):
    rates = {}
    if not isinstance(text, str):
        return None
    for entry in text.split(";"):
        value = entry.strip()
        if not value:
            continue
        if value.count("=") != 1:
            return None
        model, _, pair = value.partition("=")
        model = model.strip()
        parts = pair.strip().split("/")
        if not model or len(parts) != 2:
            return None
        try:
            input_rate, output_rate = int(parts[0].strip()), int(parts[1].strip())
        except ValueError:
            return None
        if input_rate < 0 or output_rate < 0 or model in rates:
            return None
        rates[model] = (input_rate, output_rate)
    return rates


def env_value(config, key):
    if key in config:
        return config[key]
    return DEFAULTS.get(key)


def check_production_config(config, role="api"):
    """Mirror ProductionConfigurationValidator and binding range checks without echoing values."""
    blockers = []
    if not isinstance(config, dict):
        return [{"code": "invalid_configuration", "field": "environment"}]
    environment = env_value(config, "PLATFORM_ENVIRONMENT")
    if environment != "production":
        add(blockers, "environment_not_production", "PLATFORM_ENVIRONMENT")
    if env_value(config, "PLATFORM_SECURITY_MODE") != "jwt":
        add(blockers, "security_mode_not_jwt", "PLATFORM_SECURITY_MODE")
    if not https_url(env_value(config, "PLATFORM_SECURITY_ISSUER_URI")):
        add(blockers, "security_issuer_invalid", "PLATFORM_SECURITY_ISSUER_URI")
    audience = env_value(config, "PLATFORM_SECURITY_AUDIENCE")
    if not isinstance(audience, str) or not audience.strip():
        add(blockers, "security_audience_missing", "PLATFORM_SECURITY_AUDIENCE")
    origins = env_value(config, "PLATFORM_SECURITY_ALLOWED_ORIGINS")
    if origins is None:
        origins = ""
    if isinstance(origins, str) and origins.strip():
        parts = [part.strip() for part in origins.split(",")]
        if any(not origin_url(part) for part in parts):
            add(blockers, "security_origins_invalid", "PLATFORM_SECURITY_ALLOWED_ORIGINS")
    elif not isinstance(origins, str):
        add(blockers, "security_origins_invalid", "PLATFORM_SECURITY_ALLOWED_ORIGINS")
    mode = str(env_value(config, "PLATFORM_MODEL_MODE") or "").lower()
    if mode not in ("openai", "deepseek", "ollama"):
        add(blockers, "model_mode_not_production", "PLATFORM_MODEL_MODE")
    base_url = env_value(config, "PLATFORM_MODEL_BASE_URL")
    api_key = env_value(config, "PLATFORM_MODEL_API_KEY")
    if mode in ("openai", "deepseek"):
        if not isinstance(api_key, str) or not api_key.strip():
            add(blockers, "model_api_key_missing", "PLATFORM_MODEL_API_KEY")
            api_key = ""
        elif placeholder_secret(api_key):
            add(blockers, "model_api_key_placeholder", "PLATFORM_MODEL_API_KEY")
        if mode == "openai" and not https_url(base_url):
            add(blockers, "model_base_url_invalid", "PLATFORM_MODEL_BASE_URL")
    if mode == "deepseek" and not https_url(base_url):
        add(blockers, "model_base_url_invalid", "PLATFORM_MODEL_BASE_URL")
    if mode == "ollama" and not https_url(base_url):
        add(blockers, "model_base_url_invalid", "PLATFORM_MODEL_BASE_URL")
    default_model = env_value(config, "PLATFORM_MODEL_NAME")
    if not isinstance(default_model, str) or not default_model.strip():
        add(blockers, "model_default_missing", "PLATFORM_MODEL_NAME")
        default_model = ""
    fallback = env_value(config, "PLATFORM_MODEL_FALLBACK_NAME")
    fallback = fallback.strip() if isinstance(fallback, str) and fallback.strip() else None
    allowed_raw = env_value(config, "PLATFORM_MODEL_ALLOWED_MODELS")
    if isinstance(allowed_raw, str) and allowed_raw.strip():
        allowed = [item.strip() for item in allowed_raw.split(",") if item.strip()]
    else:
        allowed = [default_model] + ([fallback] if fallback else [])
        allowed = [item for item in allowed if item]
    if (not allowed or any(not safe_text(item, SAFE_MODEL, 160) for item in allowed)
            or len(set(allowed)) != len(allowed)):
        add(blockers, "model_allowed_models_invalid", "PLATFORM_MODEL_ALLOWED_MODELS")
    if default_model and default_model not in allowed:
        add(blockers, "model_default_not_allowed", "PLATFORM_MODEL_ALLOWED_MODELS")
    if fallback and fallback not in allowed:
        add(blockers, "model_fallback_not_allowed", "PLATFORM_MODEL_FALLBACK_NAME")
    if mode == "ollama":
        for model in allowed + [default_model] + ([fallback] if fallback else []):
            if isinstance(model, str) and model.lower().endswith((":cloud", "-cloud")):
                add(blockers, "ollama_cloud_model_forbidden", "PLATFORM_MODEL_ALLOWED_MODELS")
                break
    retries = env_value(config, "PLATFORM_MODEL_RETRY_ATTEMPTS")
    try:
        retries_value = int(retries)
    except (TypeError, ValueError):
        retries_value = -1
    if not (0 <= retries_value <= 3):
        add(blockers, "model_retry_attempts_invalid", "PLATFORM_MODEL_RETRY_ATTEMPTS")
    connect_ms = parse_duration_ms(env_value(config, "PLATFORM_MODEL_CONNECT_TIMEOUT"))
    request_ms = parse_duration_ms(env_value(config, "PLATFORM_MODEL_REQUEST_TIMEOUT"))
    if connect_ms is None or connect_ms <= 0:
        add(blockers, "model_connect_timeout_invalid", "PLATFORM_MODEL_CONNECT_TIMEOUT")
    if request_ms is None or request_ms <= 0:
        add(blockers, "model_request_timeout_invalid", "PLATFORM_MODEL_REQUEST_TIMEOUT")
    backoff_ms = parse_duration_ms(env_value(config, "PLATFORM_MODEL_RETRY_BACKOFF"))
    maximum_backoff_ms = parse_duration_ms(env_value(config, "PLATFORM_MODEL_MAXIMUM_RETRY_BACKOFF"))
    if (backoff_ms is None or maximum_backoff_ms is None
            or not (1 <= backoff_ms <= 10_000) or maximum_backoff_ms < backoff_ms
            or maximum_backoff_ms > 30_000):
        add(blockers, "model_backoff_invalid", "PLATFORM_MODEL_RETRY_BACKOFF")
    concurrency = env_value(config, "PLATFORM_MODEL_MAXIMUM_CONCURRENT_REQUESTS")
    try:
        concurrency_value = int(concurrency)
    except (TypeError, ValueError):
        concurrency_value = 0
    if not (1 <= concurrency_value <= 1024):
        add(blockers, "model_concurrency_invalid", "PLATFORM_MODEL_MAXIMUM_CONCURRENT_REQUESTS")
    currency = env_value(config, "PLATFORM_BILLING_CURRENCY")
    if not isinstance(currency, str) or not re.fullmatch(r"[A-Za-z]{3}", currency):
        add(blockers, "billing_currency_invalid", "PLATFORM_BILLING_CURRENCY")
    try:
        global_input = int(env_value(config, "PLATFORM_BILLING_INPUT_RATE"))
        global_output = int(env_value(config, "PLATFORM_BILLING_OUTPUT_RATE"))
    except (TypeError, ValueError):
        global_input = global_output = -1
    if global_input < 0 or global_output < 0:
        add(blockers, "billing_rates_invalid", "PLATFORM_BILLING_INPUT_RATE")
    rates = parse_model_rates(env_value(config, "PLATFORM_BILLING_MODEL_RATES") or "")
    if rates is None:
        add(blockers, "billing_rates_invalid", "PLATFORM_BILLING_MODEL_RATES")
        rates = {}
    if mode in ("openai", "deepseek"):
        for model in allowed:
            effective = rates.get(model)
            if effective is None:
                effective = (global_input, global_output)
            if not (effective[0] > 0 and effective[1] > 0):
                add(blockers, "billing_rates_missing_for_cloud_model", "PLATFORM_BILLING_MODEL_RATES")
                break
    embedding_mode = str(env_value(config, "PLATFORM_KNOWLEDGE_EMBEDDING_MODE") or "").lower()
    if embedding_mode == "stub":
        add(blockers, "embedding_mode_stub", "PLATFORM_KNOWLEDGE_EMBEDDING_MODE")
    elif embedding_mode == "openai":
        key = env_value(config, "PLATFORM_KNOWLEDGE_EMBEDDING_KEY")
        endpoint = env_value(config, "PLATFORM_KNOWLEDGE_EMBEDDING_ENDPOINT")
        model = env_value(config, "PLATFORM_KNOWLEDGE_EMBEDDING_MODEL")
        if not isinstance(key, str) or not key.strip() or placeholder_secret(key):
            add(blockers, "embedding_key_missing", "PLATFORM_KNOWLEDGE_EMBEDDING_KEY")
        if not https_url(endpoint):
            add(blockers, "embedding_endpoint_invalid", "PLATFORM_KNOWLEDGE_EMBEDDING_ENDPOINT")
        if not isinstance(model, str) or not model.strip():
            add(blockers, "embedding_model_missing", "PLATFORM_KNOWLEDGE_EMBEDDING_MODEL")
    elif embedding_mode == "ollama":
        key = env_value(config, "PLATFORM_KNOWLEDGE_EMBEDDING_KEY")
        model = env_value(config, "PLATFORM_KNOWLEDGE_EMBEDDING_MODEL")
        if (isinstance(key, str) and key.strip()) or not isinstance(model, str) or not model.strip() \
                or model.lower().endswith((":cloud", "-cloud")):
            add(blockers, "embedding_model_invalid", "PLATFORM_KNOWLEDGE_EMBEDDING_MODEL")
    elif embedding_mode not in ("disabled",):
        add(blockers, "embedding_mode_invalid", "PLATFORM_KNOWLEDGE_EMBEDDING_MODE")
    if str(env_value(config, "PLATFORM_KNOWLEDGE_SCAN_MODE")).lower() != "clamd":
        add(blockers, "scan_mode_not_clamd", "PLATFORM_KNOWLEDGE_SCAN_MODE")
    else:
        socket_path = env_value(config, "PLATFORM_KNOWLEDGE_SCAN_SOCKET")
        if not isinstance(socket_path, str) or not socket_path.startswith("/"):
            add(blockers, "scan_socket_invalid", "PLATFORM_KNOWLEDGE_SCAN_SOCKET")
        timeout_ms = parse_duration_ms(env_value(config, "PLATFORM_KNOWLEDGE_SCAN_TIMEOUT"))
        if timeout_ms is None or not (1 <= timeout_ms <= 120_000):
            add(blockers, "scan_timeout_invalid", "PLATFORM_KNOWLEDGE_SCAN_TIMEOUT")
        try:
            scan_concurrency = int(env_value(config, "PLATFORM_KNOWLEDGE_SCAN_CONCURRENCY"))
        except (TypeError, ValueError):
            scan_concurrency = 0
        if not (1 <= scan_concurrency <= 32):
            add(blockers, "scan_concurrency_invalid", "PLATFORM_KNOWLEDGE_SCAN_CONCURRENCY")
        signature_age = parse_duration_ms(env_value(config, "PLATFORM_KNOWLEDGE_SCAN_MAXIMUM_SIGNATURE_AGE"))
        if signature_age is None or not (1000 <= signature_age <= 7 * 86_400_000):
            add(blockers, "scan_signature_age_invalid", "PLATFORM_KNOWLEDGE_SCAN_MAXIMUM_SIGNATURE_AGE")
    parser_socket = env_value(config, "PLATFORM_KNOWLEDGE_PARSER_SOCKET")
    if not isinstance(parser_socket, str) or not parser_socket.strip():
        add(blockers, "parser_socket_missing", "PLATFORM_KNOWLEDGE_PARSER_SOCKET")
    elif not parser_socket.startswith("/"):
        add(blockers, "parser_socket_invalid", "PLATFORM_KNOWLEDGE_PARSER_SOCKET")
    parser_timeout = parse_duration_ms(env_value(config, "PLATFORM_KNOWLEDGE_PARSER_TIMEOUT"))
    if parser_timeout is None or not (100 <= parser_timeout <= 120_000):
        add(blockers, "parser_timeout_invalid", "PLATFORM_KNOWLEDGE_PARSER_TIMEOUT")
    try:
        parser_concurrency = int(env_value(config, "PLATFORM_KNOWLEDGE_PARSER_CONCURRENCY"))
        parser_heap = int(env_value(config, "PLATFORM_KNOWLEDGE_PARSER_HEAP_MB"))
    except (TypeError, ValueError):
        parser_concurrency = parser_heap = 0
    if not (1 <= parser_concurrency <= 8):
        add(blockers, "parser_concurrency_invalid", "PLATFORM_KNOWLEDGE_PARSER_CONCURRENCY")
    if not (64 <= parser_heap <= 512):
        add(blockers, "parser_heap_invalid", "PLATFORM_KNOWLEDGE_PARSER_HEAP_MB")
    tool_hosts = env_value(config, "PLATFORM_TOOL_ALLOWED_HOSTS")
    if isinstance(tool_hosts, str) and "*" in tool_hosts:
        add(blockers, "tool_hosts_wildcard", "PLATFORM_TOOL_ALLOWED_HOSTS")
    try:
        pool = int(env_value(config, "PLATFORM_DATABASE_POOL_SIZE"))
    except (TypeError, ValueError):
        pool = 0
    if pool < 4:
        add(blockers, "database_pool_too_small", "PLATFORM_DATABASE_POOL_SIZE")
    observability = {
        "PLATFORM_WORKER_HEARTBEAT_INTERVAL": (1000, 60_000, "PT10S"),
        "PLATFORM_WORKER_STALE_THRESHOLD": (2000, 3_600_000, "PT30S"),
        "PLATFORM_METRICS_REFRESH_INTERVAL": (1000, 300_000, "PT15S"),
        "PLATFORM_WORKER_HEARTBEAT_RETENTION": (60_000, 2_592_000_000, "PT1H"),
    }
    durations = {}
    for key, (minimum, maximum, _) in observability.items():
        value = parse_duration_ms(env_value(config, key))
        durations[key] = value
        if value is None or not (minimum <= value <= maximum):
            add(blockers, "observability_interval_invalid", key)
    if (durations["PLATFORM_WORKER_HEARTBEAT_INTERVAL"] is not None
            and durations["PLATFORM_WORKER_STALE_THRESHOLD"] is not None
            and durations["PLATFORM_WORKER_STALE_THRESHOLD"]
            < 2 * durations["PLATFORM_WORKER_HEARTBEAT_INTERVAL"]):
        add(blockers, "worker_stale_threshold_too_small", "PLATFORM_WORKER_STALE_THRESHOLD")
    if (durations["PLATFORM_WORKER_STALE_THRESHOLD"] is not None
            and durations["PLATFORM_WORKER_HEARTBEAT_RETENTION"] is not None
            and durations["PLATFORM_WORKER_HEARTBEAT_RETENTION"]
            < 2 * durations["PLATFORM_WORKER_STALE_THRESHOLD"]):
        add(blockers, "worker_heartbeat_retention_too_small", "PLATFORM_WORKER_HEARTBEAT_RETENTION")
    if role == "worker" and str(env_value(config, "PLATFORM_RUNTIME_WORKER_ENABLED")).lower() == "false":
        add(blockers, "worker_disabled_for_worker_role", "PLATFORM_RUNTIME_WORKER_ENABLED")
    return blockers


def write_json(path, payload):
    path.write_text(json.dumps(payload, ensure_ascii=False, indent=2, allow_nan=False) + "\n",
                    encoding="utf-8")


def render_markdown(report):
    lines = ["# 目标环境预检报告", "",
             f"结论：`{report['status']}`。本报告不授予生产发布权。", "",
             f"- 环境标签：`{report.get('environmentLabel') or 'missing'}`",
             f"- 代码提交：`{report.get('revision') or 'missing'}`",
             f"- 配置版本：`{report.get('configVersion') or 'missing'}`",
             f"- 清单 SHA-256：`{report['manifestSha256']}`",
             f"- 阻断项：{len(report['blockers'])}"]
    if report.get("blockers"):
        lines += ["", "## 阻断项", ""]
        lines += [f"- `{item['code']}`（`{item['field']}`）" for item in report["blockers"]]
    if report.get("warnings"):
        lines += ["", "## 提示", ""]
        lines += [f"- `{item['code']}`（`{item['field']}`）" for item in report["warnings"]]
    secrets = report.get("secretInjection")
    if secrets is not None:
        lines += ["", "## 秘密注入检查", "",
                  f"- 已检查运行时绑定：{secrets['runtimeBindings']}",
                  f"- 缺失键：{', '.join(secrets['missingSecretKeys']) or '无'}",
                  f"- 占位值键：{', '.join(secrets['placeholderSecretKeys']) or '无'}",
                  f"- 日志扫描文件数：{secrets['logFilesScanned']}",
                  f"- 日志泄露键：{', '.join(secrets['leakedSecretKeys']) or '无'}",
                  "- 输出不包含任何秘密值。"]
    plan = report.get("deploymentPlan")
    if plan:
        budget = plan["connectionBudget"]
        lines += ["", "## 参考部署拓扑", "",
                  f"- API：{plan['topology']['api']['replicas']} 副本，每副本连接池 "
                  f"{plan['topology']['api']['poolSizePerReplica']}",
                  f"- Worker：{plan['topology']['worker']['replicas']} 副本，每副本连接池 "
                  f"{plan['topology']['worker']['poolSizePerReplica']}，无 HTTP 监听",
                  f"- 连接预算：需要 {budget['required']}，可用 {budget['available']}，"
                  f"余量 {budget['headroom']}",
                  "- 参考部署清单与 P1 至 P8 后续验证队列见 `deployment-plan.json`。"]
    lines += ["", "## 说明", "",
              "本工具仅校验目标环境描述清单的参数、无密要求与生产配置弱项，不读取真实凭据、"
              "不连接目标环境，也不替代 P1 至 P8 的目标实测与负责人评审。"]
    return "\n".join(lines) + "\n"


def prepare_output_dir(path):
    if path.exists():
        raise ValueError("output_directory_must_be_new")
    path.mkdir(mode=0o700, parents=True)


def manifest_command(args):
    try:
        candidate = Path(args.manifest)
        metadata = candidate.lstat()
        if metadata.st_size > MAX_MANIFEST_BYTES or not stat.S_ISREG(metadata.st_mode):
            print("manifest_invalid", file=sys.stderr)
            return 2
        raw = candidate.read_bytes()
        document = json.loads(raw.decode("utf-8"))
    except (OSError, UnicodeError, json.JSONDecodeError):
        print("manifest_unreadable", file=sys.stderr)
        return 2
    prepare_output_dir(args.output_dir)
    blockers, warnings, analysis = validate_manifest(document)
    secret_injection = None
    if isinstance(document, dict):
        secret_injection = check_secret_injection(document, args.secret_file, args.log_file, blockers)
    plan = build_deployment_plan(document if isinstance(document, dict) else {})
    status = "TARGET_PREFLIGHT_PASSED" if not blockers and isinstance(document, dict) \
        and document.get("classification") == "target_environment" else "PREFLIGHT_BLOCKED"
    report = {
        "schemaVersion": SCHEMA_VERSION,
        "kind": "target_preflight",
        "status": status,
        "productionReleaseAuthorized": False,
        "classification": document.get("classification") if isinstance(document, dict) else None,
        "environmentLabel": document.get("environmentLabel") if isinstance(document, dict) else None,
        "revision": document.get("revision") if isinstance(document, dict) else None,
        "configVersion": document.get("configVersion") if isinstance(document, dict) else None,
        "capturedAt": document.get("capturedAt") if isinstance(document, dict) else None,
        "manifestSha256": hashlib.sha256(raw).hexdigest(),
        "checkedDomains": list(REQUIRED_DOMAINS),
        "blockers": blockers,
        "warnings": warnings,
        "secretInjection": secret_injection,
        "deploymentPlan": plan,
        "limitations": [
            "Offline parameter validation only; no target endpoint, database or KMS probe is performed.",
            "Does not replace P1 to P8 target evidence, named owner review or release authorization.",
        ],
    }
    write_json(args.output_dir / "preflight-report.json", report)
    write_json(args.output_dir / "deployment-plan.json", plan)
    (args.output_dir / "preflight-report.md").write_text(render_markdown(report), encoding="utf-8")
    print(status)
    return 0 if status == "TARGET_PREFLIGHT_PASSED" else 2


def config_command(args):
    prepare_output_dir(args.output_dir)
    blockers = []
    secret_scan = {"missingSecretKeys": [], "placeholderSecretKeys": [],
                   "logFilesScanned": 0, "leakedSecretKeys": [], "valuesNeverEmitted": True}
    try:
        values = load_private_env(args.env_file)
    except ValueError as error:
        add(blockers, str(error), "envFile")
        values = None
    if values is not None:
        blockers.extend(check_production_config(values, args.role))
        secret_values = {
            key: value for key, value in values.items()
            if is_secret_env_key(key) and value and not placeholder_secret(value)
        }
        for key in ("PLATFORM_MODEL_API_KEY", "SPRING_DATASOURCE_PASSWORD", "SPRING_FLYWAY_PASSWORD",
                    "PLATFORM_KNOWLEDGE_EMBEDDING_KEY", "PLATFORM_IDP_SYNC_ACTIVE_SECRET",
                    "PLATFORM_IDP_SYNC_PREVIOUS_SECRET"):
            value = values.get(key)
            if value is not None and value != "" and placeholder_secret(value):
                secret_scan["placeholderSecretKeys"].append(key)
                add(blockers, "placeholder_secret_value", f"envFile.{key}")
        if args.log_file:
            try:
                scan = scan_logs_for_leaks(secret_values, args.log_file)
            except ValueError as error:
                add(blockers, str(error), "logFile")
            else:
                secret_scan["logFilesScanned"] = scan["logFilesScanned"]
                secret_scan["leakedSecretKeys"] = scan["leakedSecretKeys"]
                for key in scan["leakedSecretKeys"]:
                    add(blockers, "secret_leaked_in_log", f"logFile.{key}")
    status = "PRODUCTION_CONFIG_ACCEPTED" if not blockers else "PRODUCTION_CONFIG_REJECTED"
    report = {
        "schemaVersion": SCHEMA_VERSION,
        "kind": "production_config_check",
        "status": status,
        "productionReleaseAuthorized": False,
        "role": args.role,
        "blockers": blockers,
        "secretScan": secret_scan,
        "note": "Configuration values are never written to this report or to standard output.",
    }
    write_json(args.output_dir / "production-config-report.json", report)
    lines = ["# 生产配置检查报告", "", f"结论：`{status}`。角色：`{args.role}`。", "",
             "- 本报告不授予生产发布权，且不包含任何配置值或秘密值。", "",
             "## 阻断项", ""]
    lines += [f"- `{item['code']}`（`{item['field']}`）" for item in blockers] or ["- 无"]
    lines += ["", "## 秘密泄露扫描", "",
              f"- 扫描日志文件数：{secret_scan['logFilesScanned']}",
              f"- 占位秘密键：{', '.join(secret_scan['placeholderSecretKeys']) or '无'}",
              f"- 日志泄露键：{', '.join(secret_scan['leakedSecretKeys']) or '无'}"]
    (args.output_dir / "production-config-report.md").write_text("\n".join(lines) + "\n",
                                                               encoding="utf-8")
    print(status)
    return 0 if status == "PRODUCTION_CONFIG_ACCEPTED" else 2


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    subparsers = parser.add_subparsers(dest="command", required=True)
    manifest = subparsers.add_parser("manifest", help="validate a target environment description")
    manifest.add_argument("--manifest", type=Path, required=True)
    manifest.add_argument("--output-dir", type=Path, required=True)
    manifest.add_argument("--secret-file", type=Path)
    manifest.add_argument("--log-file", type=Path, action="append", default=[])
    manifest.set_defaults(handler=manifest_command)
    config = subparsers.add_parser("config", help="check a production environment file for weak settings")
    config.add_argument("--env-file", type=Path, required=True)
    config.add_argument("--role", choices=("api", "worker"), default="api")
    config.add_argument("--output-dir", type=Path, required=True)
    config.add_argument("--log-file", type=Path, action="append", default=[])
    config.set_defaults(handler=config_command)
    args = parser.parse_args(argv)
    try:
        return args.handler(args)
    except ValueError as error:
        print(str(error), file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
