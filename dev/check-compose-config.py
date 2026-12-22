"""Render Compose with synthetic settings. Never print rendered environments."""
import json
import os
import secrets
import subprocess
from pathlib import Path

root = Path(__file__).resolve().parents[1]
env = {k:v for k,v in os.environ.items() if not k.startswith(("PLATFORM_", "SPRING_", "COMPOSE_"))}
for key in ("POSTGRES_PASSWORD", "PLATFORM_DATABASE_RUNTIME_PASSWORD", "PLATFORM_DATABASE_MIGRATOR_PASSWORD"):
    env[key] = secrets.token_hex(24)
expected = dict(PLATFORM_MODEL_RETRY_ATTEMPTS="1", PLATFORM_MODEL_RETRY_BACKOFF="35ms",
                PLATFORM_MODEL_MAXIMUM_RETRY_BACKOFF="1s", PLATFORM_MODEL_FALLBACK_NAME="backup",
                PLATFORM_MODEL_ALLOWED_MODELS="primary,backup", PLATFORM_MODEL_NAME="primary",
                PLATFORM_MODEL_MAXIMUM_CONCURRENT_REQUESTS="7", PLATFORM_MODEL_CONNECT_TIMEOUT="3s",
                PLATFORM_MODEL_REQUEST_TIMEOUT="17s", PLATFORM_BILLING_MODEL_RATES="primary=1/2;backup=3/4",
                PLATFORM_RUNTIME_MAXIMUM_PARALLEL_RUNS="3", PLATFORM_ENVIRONMENT="production",
                PLATFORM_SECURITY_ALLOWED_ORIGINS="")
scan_expected = dict(PLATFORM_KNOWLEDGE_SCAN_MAXIMUM_SIGNATURE_AGE="36h")
env.update(expected)
env.update(scan_expected)
for overlays in ([], ["parser"], ["parser","parser-apparmor"], ["parser","clamd"], ["parser","clamd-container"]):
    cmd = ["docker", "compose", "--env-file", os.devnull, "-f", "compose.yaml"]
    for name in overlays:
        cmd.extend(["-f", f"compose.{name}.yaml"])
    services = json.loads(subprocess.check_output(cmd + ["config","--format","json"], env=env, cwd=root))["services"]
    for role in ("worker","api"):
        settings = services[role]["environment"]
        for key,value in expected.items():
            if settings.get(key) != value:
                raise SystemExit(f"Incorrect {key} on {role}")
        if "parser" in overlays and settings.get("PLATFORM_KNOWLEDGE_PARSER_SOCKET") != "/run/parser/service.sock":
            raise SystemExit(f"Missing parser on {role}")
        if any(name.startswith("clamd") for name in overlays) and settings.get("PLATFORM_KNOWLEDGE_SCAN_MODE") != "clamd":
            raise SystemExit(f"Missing scanner on {role}")
        if any(name.startswith("clamd") for name in overlays):
            for key, value in scan_expected.items():
                if settings.get(key) != value:
                    raise SystemExit(f"Incorrect signature age limit on {role}")
            if "PLATFORM_KNOWLEDGE_SCAN_MAXIMUMSIGNATUREAGE" in settings:
                raise SystemExit(f"Invalid signature age key on {role}")
    print("PASS", "base", *overlays)
