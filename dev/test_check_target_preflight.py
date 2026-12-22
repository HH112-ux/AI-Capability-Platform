#!/usr/bin/env python3
"""Contract tests for the secret-free target preflight tool."""
from __future__ import annotations

import contextlib
import copy
import importlib.util
import io
import json
import os
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "dev" / "check-target-preflight.py"
FIXTURE = ROOT / "dev" / "fixtures" / "target-environment.example.json"


def load_module():
    spec = importlib.util.spec_from_file_location("check_target_preflight", SCRIPT)
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    spec.loader.exec_module(module)
    return module


def valid_manifest():
    document = json.loads(FIXTURE.read_text(encoding="utf-8"))
    document["classification"] = "target_environment"
    return document


def codes(blockers):
    return {item["code"] for item in blockers}


def valid_config():
    return {
        "PLATFORM_ENVIRONMENT": "production",
        "PLATFORM_SECURITY_MODE": "jwt",
        "PLATFORM_SECURITY_ISSUER_URI": "https://idp.example.internal/realms/platform",
        "PLATFORM_SECURITY_AUDIENCE": "ai-capability-platform",
        "PLATFORM_SECURITY_ALLOWED_ORIGINS": "https://console.example.internal",
        "PLATFORM_MODEL_MODE": "deepseek",
        "PLATFORM_MODEL_BASE_URL": "https://api.deepseek.com/v1",
        "PLATFORM_MODEL_API_KEY": "SYNTHETIC-TEST-MODEL-KEY-0001",
        "PLATFORM_MODEL_NAME": "deepseek-chat",
        "PLATFORM_MODEL_ALLOWED_MODELS": "deepseek-chat,deepseek-reasoner",
        "PLATFORM_MODEL_FALLBACK_NAME": "deepseek-reasoner",
        "PLATFORM_MODEL_RETRY_ATTEMPTS": "2",
        "PLATFORM_MODEL_RETRY_BACKOFF": "250ms",
        "PLATFORM_MODEL_MAXIMUM_RETRY_BACKOFF": "5s",
        "PLATFORM_MODEL_REQUEST_TIMEOUT": "PT90S",
        "PLATFORM_MODEL_CONNECT_TIMEOUT": "PT5S",
        "PLATFORM_MODEL_MAXIMUM_CONCURRENT_REQUESTS": "32",
        "PLATFORM_BILLING_CURRENCY": "USD",
        "PLATFORM_BILLING_INPUT_RATE": "0",
        "PLATFORM_BILLING_OUTPUT_RATE": "0",
        "PLATFORM_BILLING_MODEL_RATES": "deepseek-chat=270000/1100000;deepseek-reasoner=550000/2200000",
        "PLATFORM_KNOWLEDGE_EMBEDDING_MODE": "disabled",
        "PLATFORM_KNOWLEDGE_SCAN_MODE": "clamd",
        "PLATFORM_KNOWLEDGE_SCAN_SOCKET": "/run/clamav/clamd.ctl",
        "PLATFORM_KNOWLEDGE_SCAN_TIMEOUT": "10s",
        "PLATFORM_KNOWLEDGE_SCAN_CONCURRENCY": "4",
        "PLATFORM_KNOWLEDGE_SCAN_MAXIMUM_SIGNATURE_AGE": "72h",
        "PLATFORM_KNOWLEDGE_PARSER_SOCKET": "/run/platform/parser.sock",
        "PLATFORM_KNOWLEDGE_PARSER_TIMEOUT": "15s",
        "PLATFORM_KNOWLEDGE_PARSER_CONCURRENCY": "2",
        "PLATFORM_KNOWLEDGE_PARSER_HEAP_MB": "192",
        "PLATFORM_TOOL_ALLOWED_HOSTS": "",
        "PLATFORM_DATABASE_POOL_SIZE": "24",
        "PLATFORM_WORKER_HEARTBEAT_INTERVAL": "PT10S",
        "PLATFORM_WORKER_STALE_THRESHOLD": "PT30S",
        "PLATFORM_METRICS_REFRESH_INTERVAL": "PT15S",
        "PLATFORM_WORKER_HEARTBEAT_RETENTION": "PT1H",
    }


def write_private(path: Path, text: str, mode=0o600):
    path.write_text(text, encoding="utf-8")
    os.chmod(path, mode)


class ManifestValidationTest(unittest.TestCase):
    module = load_module()

    def validate(self, document):
        return self.module.validate_manifest(document)[0]

    def test_example_template_fails_closed_until_classified_as_target(self):
        example = json.loads(FIXTURE.read_text(encoding="utf-8"))
        self.assertEqual({"classification_must_be_target_environment"}, codes(self.validate(example)))
        self.assertEqual(set(), codes(self.validate(valid_manifest())))

    def test_weak_compute_redundancy_and_headroom_rejected(self):
        document = valid_manifest()
        document["compute"]["api"]["nodes"] = 1
        document["compute"]["worker"]["memoryMiBPerNode"] = 1024
        document["compute"]["api"]["plannedPeakCpuPercent"] = 95
        document["compute"]["runtime"]["parserHeapMb"] = 32
        found = codes(self.validate(document))
        self.assertTrue({"insufficient_node_redundancy", "insufficient_memory",
                         "insufficient_capacity_headroom", "invalid_parser_heap"} <= found)

    def test_database_version_protection_and_budget_rejected(self):
        document = valid_manifest()
        database = document["database"]
        database["version"] = "17.9"
        database["pgvectorVersion"] = "0.7.0"
        database["tlsRequired"] = False
        database["pitrEnabled"] = False
        database["maximumConnections"] = 100
        database["lastRestoreDrill"]["observedRtoSeconds"] = 7200
        database["lastRestoreDrill"]["occurredAt"] = "2026-01-01T00:00:00Z"
        found = codes(self.validate(document))
        self.assertTrue({
            "unsupported_database_version", "unsupported_pgvector_version",
            "database_protection_missing", "database_connection_budget_exceeded",
            "restore_drill_exceeds_approved_bound", "stale_or_future_restore_drill",
        } <= found)

    def test_storage_free_space_and_growth_rejected(self):
        document = valid_manifest()
        document["storage"]["volumes"]["database"].update({"sizeGiB": 100, "freeGiB": 10,
                                                            "dailyGrowthGiB": 2})
        document["storage"]["volumes"]["logs"]["freeGiB"] = 10
        document["storage"]["volumes"]["parserTemp"]["sizeGiB"] = 5
        found = codes(self.validate(document))
        self.assertTrue({"insufficient_free_space", "projected_fill_within_90_days",
                         "insufficient_volume_size"} <= found)

    def test_network_wildcards_broad_ingress_and_clock_skew_rejected(self):
        document = valid_manifest()
        network = document["network"]
        network["denyByDefault"] = False
        network["tlsMinimumVersion"] = "1.0"
        network["maxClockSkewSeconds"] = 60
        network["apiIngress"]["allowedSourceCidrs"] = ["0.0.0.0/0"]
        network["egress"][0]["host"] = "*"
        found = codes(self.validate(document))
        self.assertTrue({"egress_not_deny_by_default", "weak_tls_minimum",
                         "excessive_clock_skew", "ingress_cidr_too_broad",
                         "wildcard_or_invalid_egress_host"} <= found)

    def test_model_endpoints_rates_egress_and_ollama_cloud_models_rejected(self):
        document = valid_manifest()
        providers = document["modelEndpoints"]["providers"]
        deepseek = providers[0]
        deepseek["inputRateMicrounitsPerMillion"] = 0
        deepseek["dataEgressApproved"] = False
        providers[1]["models"] = ["qwen3.5:9b-mlx", "remote-model:cloud"]
        providers[1]["dataEgressApproved"] = True
        document["modelEndpoints"]["corpus"]["approved"] = False
        found = codes(self.validate(document))
        self.assertTrue({"cloud_model_requires_positive_rates", "cloud_egress_not_approved",
                         "cloud_ollama_model_forbidden", "local_ollama_must_not_require_egress",
                         "corpus_not_approved"} <= found)

    def test_model_loopback_and_insecure_endpoints_rejected(self):
        document = valid_manifest()
        document["modelEndpoints"]["providers"][0]["baseUrl"] = "http://api.deepseek.com/v1"
        document["modelEndpoints"]["providers"][1]["baseUrl"] = "https://127.0.0.1:11434"
        document["modelEndpoints"]["providers"][0]["defaultModel"] = "unlisted-model"
        found = codes(self.validate(document))
        self.assertIn("model_endpoint_not_https_non_loopback", found)
        self.assertIn("default_model_not_allowed", found)

    def test_identity_provider_weak_parameters_rejected(self):
        document = valid_manifest()
        idp = document["identityProvider"]
        idp["issuerUri"] = "http://idp.example.internal/realms/platform"
        idp["revocationProtocol"] = "scim"
        idp["observedPropagationSeconds"] = 120
        idp["previousKeyId"] = idp["activeKeyId"]
        idp["approvalSeparationVerified"] = False
        found = codes(self.validate(document))
        self.assertTrue({"idp_issuer_not_https_non_loopback", "unsupported_revocation_protocol",
                         "propagation_exceeds_budget", "idp_key_ids_must_differ",
                         "idp_control_missing"} <= found)

    def test_monitoring_histogram_and_oncall_parameters_rejected(self):
        document = valid_manifest()
        prometheus = document["monitoring"]["prometheus"]
        prometheus["scrapeIntervalSeconds"] = 120
        prometheus["histogramBucketsEnabled"] = False
        prometheus["histogramBuckets"]["http"] = ["1s", "100ms", "10s"]
        prometheus["histogramBuckets"]["model"] = ["1s", "2s"]
        document["monitoring"]["alertmanager"]["onCallRotation"] = ""
        found = codes(self.validate(document))
        self.assertTrue({"invalid_scrape_interval", "latency_histograms_disabled",
                         "histogram_buckets_not_ascending", "histogram_buckets_too_narrow",
                         "missing_oncall_governance"} <= found)

    def test_kms_and_offsite_weak_protection_rejected(self):
        document = valid_manifest()
        kms = document["keyManagement"]
        kms["hardwareBacked"] = False
        kms["signingAlgorithm"] = "RSA_SHA1"
        kms["transparency"] = {"mode": "approved_offline"}
        offsite = document["offsiteStorage"]
        offsite["region"] = offsite["primaryRegion"]
        offsite["objectLockEnabled"] = False
        offsite["retentionDays"] = 3
        offsite["encryption"] = "none"
        offsite["approvedRpoSeconds"] = 0
        found = codes(self.validate(document))
        self.assertTrue({"kms_control_missing", "weak_signing_algorithm",
                         "missing_offline_policy_approval", "offsite_region_must_differ",
                         "offsite_protection_missing", "insufficient_object_lock_retention",
                         "weak_offsite_encryption", "invalid_approved_rpo"} <= found)

    def test_secret_bindings_and_plaintext_manifest_values_rejected(self):
        document = valid_manifest()
        document["secrets"]["bindings"] = [
            binding for binding in document["secrets"]["bindings"]
            if binding["name"] != "kms-credentials"
        ]
        document["secrets"]["bindings"][0]["present"] = False
        document["secrets"]["bindings"][1]["delivery"] = "baked_image"
        document["secrets"]["bindings"][2]["envKeys"] = ["WRONG_ENV_KEY"]
        found = codes(self.validate(document))
        self.assertTrue({"missing_required_secret_binding", "secret_not_injected",
                         "unsafe_secret_delivery", "secret_env_mapping_mismatch"} <= found)

        leaked = valid_manifest()
        leaked["notes"] = {"password": "SYNTHETIC-TEST-MANIFEST-PASSWORD-0002"}
        leaked["identityProvider"]["issuerUri"] = "https://sk-SYNTHETICCREDENTIAL0003.example/v1"
        found = codes(self.validate(leaked))
        self.assertTrue({"secret_value_in_manifest", "secret_like_value_in_manifest"} <= found)
        rendered = json.dumps(sorted(found))
        self.assertNotIn("SYNTHETIC-TEST-MANIFEST-PASSWORD-0002", rendered)
        self.assertNotIn("https://sk-SYNTHETICCREDENTIAL0003.example/v1", rendered)

    def test_reference_deployment_plan_is_deterministic_and_secret_free(self):
        document = valid_manifest()
        first = self.module.build_deployment_plan(document)
        second = self.module.build_deployment_plan(document)
        self.assertEqual(first, second)
        self.assertFalse(first["productionReleaseAuthorized"])
        self.assertEqual(116, first["connectionBudget"]["required"])
        self.assertTrue(first["connectionBudget"]["withinBudget"])
        self.assertEqual("production", first["environmentTemplate"]["api"]["PLATFORM_ENVIRONMENT"])
        self.assertEqual("none", first["environmentTemplate"]["worker"]["SPRING_MAIN_WEB_APPLICATION_TYPE"])
        serialized = json.dumps(first)
        self.assertNotIn("synthetic-deepseek-key", serialized)
        self.assertTrue(all(item["valueIncluded"] is False for item in first["secretBindings"]))


class SecretInjectionAndCliTest(unittest.TestCase):
    module = load_module()
    runtime_keys = (
        ("SPRING_DATASOURCE_PASSWORD", "SyntheticRuntimePassword-0001"),
        ("SPRING_FLYWAY_PASSWORD", "SyntheticMigratorPassword-0002"),
        ("PLATFORM_MODEL_API_KEY", "SYNTHETIC-TEST-MODEL-KEY-0001"),
        ("PLATFORM_IDP_SYNC_ACTIVE_SECRET", "SyntheticIdpActiveSecret-0004-abcdefghijklmnop"),
        ("PLATFORM_IDP_SYNC_PREVIOUS_SECRET", "SyntheticIdpPreviousSecret-0005-abcdefghijklmnop"),
    )

    def secret_text(self):
        return "\n".join(f"{key}={value}" for key, value in self.runtime_keys) + "\n"

    def run_cli(self, arguments):
        output = io.StringIO()
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(io.StringIO()):
            code = self.module.main(arguments)
        return code, output.getvalue()

    def test_manifest_cli_with_private_secret_file_passes_without_echo(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            manifest = root / "target.json"
            manifest.write_text(json.dumps(valid_manifest()), encoding="utf-8")
            secret_file = root / "runtime.env"
            write_private(secret_file, self.secret_text())
            output_dir = root / "out"
            code, stdout = self.run_cli(["manifest", "--manifest", str(manifest),
                                         "--output-dir", str(output_dir),
                                         "--secret-file", str(secret_file)])
            self.assertEqual(0, code, stdout)
            report_text = (output_dir / "preflight-report.json").read_text(encoding="utf-8")
            markdown = (output_dir / "preflight-report.md").read_text(encoding="utf-8")
            plan_text = (output_dir / "deployment-plan.json").read_text(encoding="utf-8")
            for _, secret in self.runtime_keys:
                self.assertNotIn(secret, report_text)
                self.assertNotIn(secret, markdown)
                self.assertNotIn(secret, plan_text)
                self.assertNotIn(secret, stdout)
            report = json.loads(report_text)
            self.assertEqual("TARGET_PREFLIGHT_PASSED", report["status"])
            self.assertFalse(report["productionReleaseAuthorized"])

    def test_manifest_cli_rejects_missing_placeholder_and_leaked_secrets(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            manifest = root / "target.json"
            manifest.write_text(json.dumps(valid_manifest()), encoding="utf-8")
            secret_file = root / "runtime.env"
            lines = [f"{key}={value}" for key, value in self.runtime_keys[1:]]
            lines = [line for line in lines if not line.startswith("SPRING_FLYWAY_PASSWORD=")]
            lines.append("SPRING_FLYWAY_PASSWORD=changeme-short")
            write_private(secret_file, "\n".join(lines) + "\n")
            log_file = root / "startup.log"
            log_file.write_text("connected with " + self.runtime_keys[2][1] + "\n", encoding="utf-8")
            output_dir = root / "out"
            code, _ = self.run_cli(["manifest", "--manifest", str(manifest),
                                    "--output-dir", str(output_dir),
                                    "--secret-file", str(secret_file),
                                    "--log-file", str(log_file)])
            self.assertEqual(2, code)
            text = (output_dir / "preflight-report.json").read_text(encoding="utf-8")
            report = json.loads(text)
            found = codes(report["blockers"])
            self.assertTrue({"missing_injected_secret", "placeholder_secret_value",
                             "secret_leaked_in_log"} <= found)
            for _, secret in self.runtime_keys:
                self.assertNotIn(secret, text)
            self.assertNotIn("replace-with-a-random-password", text)
            self.assertIn("SPRING_MODEL_API_KEY".replace("SPRING_MODEL", "PLATFORM_MODEL"),
                          report["secretInjection"]["leakedSecretKeys"])

    def test_insecure_secret_file_permissions_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            manifest = root / "target.json"
            manifest.write_text(json.dumps(valid_manifest()), encoding="utf-8")
            secret_file = root / "runtime.env"
            write_private(secret_file, self.secret_text(), mode=0o644)
            output_dir = root / "out"
            code, _ = self.run_cli(["manifest", "--manifest", str(manifest),
                                    "--output-dir", str(output_dir),
                                    "--secret-file", str(secret_file)])
            self.assertEqual(2, code)
            report = json.loads((output_dir / "preflight-report.json").read_text(encoding="utf-8"))
            self.assertIn("private_file_insecure", codes(report["blockers"]))

    def test_example_template_via_cli_is_blocked(self):
        with tempfile.TemporaryDirectory() as directory:
            output_dir = Path(directory) / "out"
            code, stdout = self.run_cli(["manifest", "--manifest", str(FIXTURE),
                                         "--output-dir", str(output_dir)])
            self.assertEqual(2, code)
            self.assertIn("PREFLIGHT_BLOCKED", stdout)
            report = json.loads((output_dir / "preflight-report.json").read_text(encoding="utf-8"))
            self.assertIn("classification_must_be_target_environment", codes(report["blockers"]))


class ProductionConfigTest(unittest.TestCase):
    module = load_module()

    def check(self, config, role="api"):
        return codes(self.module.check_production_config(config, role))

    def test_complete_production_configuration_accepted(self):
        self.assertEqual(set(), self.check(valid_config()))
        self.assertEqual(set(), self.check(valid_config(), role="worker"))

    def test_weak_defaults_report_every_rejected_area(self):
        config = dict(self.module.DEFAULTS)
        config.update({
            "PLATFORM_SECURITY_AUDIENCE": "",
            "PLATFORM_TOOL_ALLOWED_HOSTS": "*",
            "PLATFORM_DATABASE_POOL_SIZE": "3",
        })
        found = self.check(config)
        self.assertTrue({
            "environment_not_production", "security_mode_not_jwt", "security_issuer_invalid",
            "security_audience_missing", "security_origins_invalid", "model_mode_not_production",
            "scan_mode_not_clamd", "parser_socket_missing", "tool_hosts_wildcard",
            "database_pool_too_small",
        } <= found)

    def test_cloud_model_requires_positive_rates_for_every_allowed_model(self):
        config = valid_config()
        config["PLATFORM_BILLING_MODEL_RATES"] = "deepseek-chat=270000/1100000"
        self.assertIn("billing_rates_missing_for_cloud_model", self.check(config))
        config["PLATFORM_BILLING_MODEL_RATES"] = "deepseek-chat=1/1;deepseek-reasoner=0/0"
        self.assertIn("billing_rates_missing_for_cloud_model", self.check(config))
        config["PLATFORM_BILLING_MODEL_RATES"] = "deepseek-chat=1/1;deepseek-reasoner=2/3"
        self.assertEqual(set(), self.check(config))
        config["PLATFORM_BILLING_MODEL_RATES"] = "deepseek-chat=1/1;deepseek-chat=2/2"
        self.assertIn("billing_rates_invalid", self.check(config))

    def test_local_ollama_accepts_confirmed_zero_rates_and_rejects_cloud_models(self):
        config = valid_config()
        config.update({
            "PLATFORM_MODEL_MODE": "ollama",
            "PLATFORM_MODEL_BASE_URL": "https://ollama.internal.example",
            "PLATFORM_MODEL_NAME": "qwen3.5:9b-mlx",
            "PLATFORM_MODEL_ALLOWED_MODELS": "qwen3.5:9b-mlx",
            "PLATFORM_MODEL_FALLBACK_NAME": "",
            "PLATFORM_BILLING_MODEL_RATES": "",
        })
        self.assertEqual(set(), self.check(config))
        config["PLATFORM_MODEL_ALLOWED_MODELS"] = "qwen3.5:9b-mlx,remote-model:cloud"
        self.assertIn("ollama_cloud_model_forbidden", self.check(config))

    def test_model_and_embedding_insecure_settings_rejected(self):
        config = valid_config()
        config["PLATFORM_MODEL_API_KEY"] = ""
        config["PLATFORM_MODEL_BASE_URL"] = "http://api.deepseek.com/v1"
        config["PLATFORM_KNOWLEDGE_EMBEDDING_MODE"] = "stub"
        config["PLATFORM_TOOL_ALLOWED_HOSTS"] = "*.example.internal"
        config["PLATFORM_MODEL_RETRY_ATTEMPTS"] = "9"
        found = self.check(config)
        self.assertTrue({"model_api_key_missing", "model_base_url_invalid",
                         "embedding_mode_stub", "tool_hosts_wildcard",
                         "model_retry_attempts_invalid"} <= found)

    def test_observability_and_role_settings_rejected(self):
        config = valid_config()
        config["PLATFORM_WORKER_STALE_THRESHOLD"] = "PT40S"
        config["PLATFORM_WORKER_HEARTBEAT_RETENTION"] = "PT1M"
        config["PLATFORM_RUNTIME_WORKER_ENABLED"] = "false"
        found = self.check(config, role="worker")
        self.assertTrue({"worker_heartbeat_retention_too_small",
                         "worker_disabled_for_worker_role"} <= found)
        short = valid_config()
        short["PLATFORM_WORKER_STALE_THRESHOLD"] = "PT10S"
        self.assertIn("worker_stale_threshold_too_small", self.check(short))

    def test_config_cli_never_echoes_secret_values_and_detects_log_leaks(self):
        config = valid_config()
        sentinel = config["PLATFORM_MODEL_API_KEY"]
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            env_file = root / "production.env"
            write_private(env_file, "\n".join(f"{key}={value}" for key, value in config.items()) + "\n")
            log_file = root / "api.log"
            log_file.write_text("upstream request Authorization: " + sentinel + "\n", encoding="utf-8")
            output_dir = root / "out"
            output = io.StringIO()
            with contextlib.redirect_stdout(output):
                code = self.module.main(["config", "--env-file", str(env_file), "--role", "api",
                                         "--log-file", str(log_file), "--output-dir", str(output_dir)])
            self.assertEqual(2, code)
            self.assertNotIn(sentinel, output.getvalue())
            json_text = (output_dir / "production-config-report.json").read_text(encoding="utf-8")
            markdown = (output_dir / "production-config-report.md").read_text(encoding="utf-8")
            self.assertNotIn(sentinel, json_text)
            self.assertNotIn(sentinel, markdown)
            report = json.loads(json_text)
            self.assertEqual("PRODUCTION_CONFIG_REJECTED", report["status"])
            self.assertIn("secret_leaked_in_log", codes(report["blockers"]))
            self.assertIn("PLATFORM_MODEL_API_KEY", report["secretScan"]["leakedSecretKeys"])

    def test_config_cli_accepts_clean_production_env(self):
        config = valid_config()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            env_file = root / "production.env"
            write_private(env_file, "\n".join(f"{key}={value}" for key, value in config.items()) + "\n")
            log_file = root / "clean.log"
            log_file.write_text("startup complete without credentials\n", encoding="utf-8")
            output_dir = root / "out"
            output = io.StringIO()
            with contextlib.redirect_stdout(output):
                code = self.module.main(["config", "--env-file", str(env_file), "--role", "api",
                                         "--log-file", str(log_file), "--output-dir", str(output_dir)])
            self.assertEqual(0, code)
            self.assertIn("PRODUCTION_CONFIG_ACCEPTED", output.getvalue())
            report = json.loads((output_dir / "production-config-report.json").read_text(encoding="utf-8"))
            self.assertEqual([], report["blockers"])
            self.assertEqual([], report["secretScan"]["leakedSecretKeys"])
            self.assertNotIn(config["PLATFORM_MODEL_API_KEY"],
                             (output_dir / "production-config-report.json").read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
