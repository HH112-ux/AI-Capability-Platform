#!/usr/bin/env python3
"""Validate OpenAPI 3.1 essentials and fail on removed operations or response contracts."""

import argparse
import json
import re
from pathlib import Path

METHODS = {"get", "post", "put", "patch", "delete", "head", "options"}
PUBLIC_OPERATIONS = {
    ("GET", "/api/v1/health"),
    ("POST", "/api/v1/integrations/idp/revocation-events"),
}
UPLOAD_TASK_OPERATION = (
    "POST",
    "/api/v1/apps/{applicationId}/admin/knowledge/{spaceKey}/upload-tasks",
)


def operations(document):
    result = {}
    for path, item in document.get("paths", {}).items():
        for method, operation in item.items():
            if method.lower() in METHODS:
                result[(method.upper(), path)] = operation
    return result


def effective_security(document, operation):
    if "security" in operation:
        return operation["security"]
    return document.get("security", [])


def validate_security(document, current):
    schemes = set(document.get("components", {}).get("securitySchemes", {}))
    for key, operation in current.items():
        security = effective_security(document, operation)
        if key in PUBLIC_OPERATIONS:
            if security:
                raise SystemExit(f"public operation must not require authentication: {key[0]} {key[1]}")
            continue
        if not security:
            raise SystemExit(f"protected operation has no authentication requirement: {key[0]} {key[1]}")
        for requirement in security:
            if not requirement or set(requirement) - schemes:
                raise SystemExit(f"operation references an undefined security scheme: {key[0]} {key[1]}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("current", type=Path)
    parser.add_argument("--baseline", type=Path)
    args = parser.parse_args()
    current = json.loads(args.current.read_text(encoding="utf-8"))
    if not current.get("openapi", "").startswith("3.1."):
        raise SystemExit("OpenAPI document must declare version 3.1")
    if not current.get("paths") or not current.get("components", {}).get("schemas"):
        raise SystemExit("OpenAPI paths and schemas must not be empty")
    current_operations = operations(current)
    for (method, path), operation in current_operations.items():
        if "responses" not in operation:
            raise SystemExit(f"{method} {path} has no responses")
        if not any(str(code).startswith("2") for code in operation["responses"]):
            raise SystemExit(f"{method} {path} has no successful response")
        if re.search(r"(?:internal|admin-debug|test-only)", path, re.I):
            raise SystemExit(f"non-public path is present in the contract: {path}")
    validate_security(current, current_operations)
    upload = current_operations.get(UPLOAD_TASK_OPERATION)
    if upload is not None:
        accepted = upload["responses"].get("202", {})
        headers = accepted.get("headers", {})
        if "Location" not in headers:
            raise SystemExit("upload task creation must document the 202 response and Location header")
    if args.baseline and args.baseline.exists():
        previous = operations(json.loads(args.baseline.read_text(encoding="utf-8")))
        present = operations(current)
        for key in sorted(previous.keys() - present.keys()):
            raise SystemExit(f"breaking removal: {key[0]} {key[1]}")
        for key in previous.keys() & present.keys():
            before = set(previous[key].get("responses", {}))
            after = set(present[key].get("responses", {}))
            if before - after:
                raise SystemExit(f"breaking response removal in {key[0]} {key[1]}: {sorted(before - after)}")
            before_parameters = {(item.get("in"), item.get("name")) for item in previous[key].get("parameters", [])}
            after_parameters = {(item.get("in"), item.get("name")) for item in present[key].get("parameters", [])}
            if before_parameters - after_parameters:
                raise SystemExit(
                    f"breaking parameter removal in {key[0]} {key[1]}: "
                    f"{sorted(before_parameters - after_parameters)}")
    print(f"OpenAPI PASS: {len(current_operations)} operations")


if __name__ == "__main__":
    main()
