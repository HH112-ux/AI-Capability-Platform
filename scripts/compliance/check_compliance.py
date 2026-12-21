#!/usr/bin/env python3
"""Validate generated SBOM, license inventory, and third-party notices."""

from __future__ import annotations

import argparse
import json
import re
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path
from typing import Any


KNOWN_LICENSES = {
    "Apache-2.0",
    "BSD-2-Clause",
    "BSD-3-Clause",
    "CC0-1.0",
    "EPL-2.0",
    "GPL-2.0-with-classpath-exception",
    "LGPL-2.1-only",
    "LGPL-2.1-or-later",
    "MIT",
    "MIT-0",
}
PERMISSIVE_LICENSES = {
    "Apache-2.0",
    "BSD-2-Clause",
    "BSD-3-Clause",
    "CC0-1.0",
    "MIT",
    "MIT-0",
}
EXPECTED_NORMALIZATIONS = {
    "org.antlr:antlr-runtime:3.5.3",
    "org.antlr:ST4:4.3.4",
    "com.tngtech.archunit:archunit:1.5.1",
}
EXPECTED_EMBEDDED_HOSTS = {
    "org.postgresql:postgresql:42.7.15",
    "com.github.docker-java:docker-java-transport-zerodep:3.7.1",
    "org.testcontainers:testcontainers:2.0.5",
}
FORBIDDEN_TEXT_PATTERNS = [
    re.compile(r"/Users/"),
    re.compile(r"/private/tmp"),
    re.compile(r"file://"),
    re.compile(r"-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----"),
    re.compile(r"\bgh[pousr]_[A-Za-z0-9]{20,}\b"),
    re.compile(r"\bsk-[A-Za-z0-9]{20,}\b"),
]


def require(condition: bool, message: str) -> None:
    if not condition:
        raise SystemExit(f"compliance validation failed: {message}")


def load_json(path: Path) -> dict[str, Any]:
    return json.loads(path.read_text(encoding="utf-8"))


def license_ids(component: dict[str, Any]) -> list[str]:
    result = []
    for entry in component.get("licenses", []):
        require(isinstance(entry, dict), "license entry is not an object")
        require("expression" not in entry, "compound license expressions need explicit validation")
        license_obj = entry.get("license")
        require(isinstance(license_obj, dict), "license object is missing")
        license_id = license_obj.get("id")
        require(isinstance(license_id, str) and bool(license_id), "license id is missing")
        require(license_id in KNOWN_LICENSES, f"unexpected license id {license_id!r}")
        require(
            isinstance(license_obj.get("url"), str) and license_obj["url"].startswith("https://"),
            f"license {license_id} has no HTTPS reference URL",
        )
        result.append(license_id)
    require(bool(result), f"{component.get('purl')} has no license")
    return sorted(result)


def validate_sensitive_text(path: Path, text: str) -> None:
    for pattern in FORBIDDEN_TEXT_PATTERNS:
        match = pattern.search(text)
        require(match is None, f"{path.name} contains forbidden pattern {pattern.pattern!r}")


def validate_sbom(sbom: dict[str, Any], path: Path) -> list[dict[str, Any]]:
    require(sbom.get("bomFormat") == "CycloneDX", "bomFormat must be CycloneDX")
    require(sbom.get("specVersion") == "1.6", "specVersion must be 1.6")
    require(sbom.get("version") == 1, "SBOM version must be 1")
    require("serialNumber" not in sbom, "serialNumber must be omitted for reproducibility")

    metadata = sbom.get("metadata", {})
    timestamp = metadata.get("timestamp")
    require(isinstance(timestamp, str), "metadata.timestamp is missing")
    parsed = datetime.strptime(timestamp, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
    require(parsed.isoformat() == timestamp.replace("Z", "+00:00"), "timestamp is not canonical UTC")

    root = metadata.get("component", {})
    require(root.get("group") and root.get("name") and root.get("version"), "root component incomplete")
    require(root.get("bom-ref") == root.get("purl"), "root bom-ref must match purl")
    require(license_ids(root) == ["MIT"], "root project license must be MIT")

    components = sbom.get("components", [])
    require(bool(components), "SBOM components are empty")
    refs = set()
    coordinates = set()
    direct_refs = set()
    for component in components:
        for key in ("group", "name", "version", "purl", "bom-ref"):
            require(isinstance(component.get(key), str) and component[key], f"missing {key}")
        require(component["bom-ref"] == component["purl"], "component bom-ref must match purl")
        require(component["purl"] not in refs, f"duplicate bom-ref {component['purl']}")
        refs.add(component["purl"])
        coord = f"{component['group']}:{component['name']}:{component['version']}"
        require(coord not in coordinates, f"duplicate coordinate {coord}")
        coordinates.add(coord)

        props = component.get("properties", [])
        names = [item.get("name") for item in props]
        require(len(names) == len(set(names)), f"duplicate properties on {coord}")
        props_by_name = {item["name"]: item["value"] for item in props}
        scopes = props_by_name.get("platform.maven.scopes", "").split(",")
        require(scopes and set(scopes) <= {"compile", "runtime", "test"}, f"bad scopes on {coord}")
        require(
            props_by_name.get("platform.maven.direct") in {"true", "false"},
            f"missing direct flag on {coord}",
        )
        if props_by_name["platform.maven.direct"] == "true":
            direct_refs.add(component["purl"])
        license_ids(component)
        hashes = {item.get("alg") for item in component.get("hashes", []) if item.get("content")}
        require("SHA-256" in hashes, f"SHA-256 missing on {coord}")

    require(len(refs) == len(components), "component reference count mismatch")
    dependencies = sbom.get("dependencies", [])
    require(bool(dependencies), "dependency graph is empty")
    dependency_refs = [item.get("ref") for item in dependencies]
    require(len(dependency_refs) == len(set(dependency_refs)), "duplicate dependency graph refs")
    allowed_refs = refs | {root["bom-ref"]}
    require(set(dependency_refs) == allowed_refs, "dependency graph does not cover every component")
    for dependency in dependencies:
        targets = dependency.get("dependsOn", [])
        require(targets == sorted(set(targets)), f"dependsOn not normalized for {dependency['ref']}")
        require(set(targets) <= allowed_refs, f"unknown dependency target under {dependency['ref']}")
    root_dependency = next(
        item for item in dependencies if item["ref"] == root["bom-ref"]
    )
    require(
        set(root_dependency["dependsOn"]) == direct_refs,
        "root dependency edges do not match components marked direct",
    )

    validate_sensitive_text(path, json.dumps(sbom, ensure_ascii=False))
    return components


def validate_inventory(
    inventory: dict[str, Any],
    sbom: dict[str, Any],
    sbom_components: list[dict[str, Any]],
    path: Path,
) -> dict[str, dict[str, Any]]:
    require(inventory.get("schemaVersion") == 1, "inventory schemaVersion must be 1")
    root = sbom["metadata"]["component"]
    project = inventory.get("project", {})
    require(project.get("groupId") == root["group"], "project groupId mismatch")
    require(project.get("artifactId") == root["name"], "project artifactId mismatch")
    require(project.get("version") == root["version"], "project version mismatch")
    require(project.get("purl") == root["purl"], "project purl mismatch")
    require(project.get("license") == "MIT", "project license mismatch")
    require(
        inventory.get("snapshotTimestamp") == sbom["metadata"]["timestamp"],
        "snapshot timestamp differs from SBOM",
    )
    generator = inventory.get("generator", {})
    require(generator.get("serialNumberIncluded") is False, "serial number setting mismatch")
    require(
        generator.get("sbom") == "org.cyclonedx:cyclonedx-maven-plugin:2.9.3",
        "unexpected SBOM generator version",
    )
    require(
        generator.get("dependencyTree")
        == "org.apache.maven.plugins:maven-dependency-plugin:3.11.0",
        "unexpected dependency tree generator version",
    )

    components = inventory.get("components", [])
    require(bool(components), "inventory components are empty")
    by_coordinate: dict[str, dict[str, Any]] = {}
    sbom_by_ref = {component["purl"]: component for component in sbom_components}
    for component in components:
        coord = component.get("coordinate")
        require(isinstance(coord, str) and coord.count(":") == 2, "bad component coordinate")
        require(coord not in by_coordinate, f"duplicate inventory coordinate {coord}")
        by_coordinate[coord] = component
        expected = f"{component['group']}:{component['artifact']}:{component['version']}"
        require(coord == expected, f"coordinate mismatch for {coord}")
        sbom_component = sbom_by_ref.get(component.get("purl"))
        require(sbom_component is not None, f"{coord} missing from SBOM")
        require(sbom_component["purl"] == component["purl"], f"purl mismatch for {coord}")
        inv_licenses = component.get("licenses", [])
        inv_ids = sorted(item.get("id") for item in inv_licenses)
        require(inv_ids == license_ids(sbom_component), f"license mismatch for {coord}")
        require(all(item.get("url", "").startswith("https://") for item in inv_licenses), f"bad license URL for {coord}")
        maven = component.get("maven", {})
        scopes = maven.get("scopes", [])
        require(scopes and set(scopes) <= {"compile", "runtime", "test"}, f"invalid scopes for {coord}")
        require(scopes == sorted(scopes, key={"compile": 0, "runtime": 1, "test": 2}.get), f"scopes not sorted for {coord}")
        require(isinstance(maven.get("direct"), bool), f"direct flag missing for {coord}")
        props = {item["name"]: item["value"] for item in sbom_component["properties"]}
        require(props["platform.maven.scopes"] == ",".join(scopes), f"scope property drift for {coord}")
        require(
            props["platform.maven.direct"] == ("true" if maven["direct"] else "false"),
            f"direct property drift for {coord}",
        )

    require(len(by_coordinate) == len(components), "inventory coordinate count mismatch")
    require(len(components) == len(sbom_components), "inventory and SBOM component counts differ")

    summary = inventory.get("summary", {})
    direct_count = sum(1 for item in components if item["maven"]["direct"])
    scope_counts = Counter(
        scope for item in components for scope in item["maven"]["scopes"]
    )
    license_counts = Counter(
        item["id"] for component in components for item in component["licenses"]
    )
    require(summary.get("totalComponents") == len(components), "total component count mismatch")
    require(summary.get("directComponents") == direct_count, "direct component count mismatch")
    require(
        summary.get("transitiveComponents") == len(components) - direct_count,
        "transitive component count mismatch",
    )
    require(
        summary.get("scopeCounts") == {scope: scope_counts[scope] for scope in ("compile", "runtime", "test")},
        "scope summary mismatch",
    )
    require(summary.get("licenseCounts") == dict(sorted(license_counts.items())), "license summary mismatch")

    normalizations = inventory.get("licenseNormalizations", [])
    require(
        {item["component"] for item in normalizations} == EXPECTED_NORMALIZATIONS,
        "license normalization set mismatch",
    )
    for item in normalizations:
        require(item.get("evidence"), f"normalization lacks evidence for {item['component']}")
        require(
            "BSD-4-Clause" not in {lic["id"] for lic in item["normalizedLicenses"]},
            "BSD-4-Clause remained after normalization",
        )
        host = by_coordinate[item["component"]]
        require(
            any(prop["name"] == "platform.license.normalized" for prop in sbom_by_ref[host["purl"]]["properties"]),
            f"normalized marker missing for {item['component']}",
        )

    expected_review = set()
    for component in components:
        ids = [item["id"] for item in component["licenses"]]
        if len(ids) > 1 or any(license_id not in PERMISSIVE_LICENSES for license_id in ids):
            expected_review.add(component["coordinate"])
    review_items = inventory.get("reviewItems", [])
    require(
        {item["component"] for item in review_items} == expected_review,
        "review item set mismatch",
    )
    for item in review_items:
        require(item.get("review") and item.get("categories"), f"review item incomplete: {item}")

    embedded = inventory.get("embeddedAudit", [])
    require(
        {item["hostComponent"] for item in embedded} == EXPECTED_EMBEDDED_HOSTS,
        "embedded audit host set mismatch",
    )
    for item in embedded:
        require(item["hostComponent"] in by_coordinate, f"missing embedded host {item['hostComponent']}")
        require(item.get("status") in {"reviewed", "needs-review"}, "bad embedded audit status")
        require(bool(item.get("findings")), f"embedded audit has no findings for {item['hostComponent']}")

    validate_sensitive_text(path, json.dumps(inventory, ensure_ascii=False))
    return by_coordinate


def validate_notices(
    text: str, by_coordinate: dict[str, dict[str, Any]], path: Path
) -> None:
    require(text.startswith("# 第三方开源组件声明\n"), "notices header missing")
    require("scripts/generate-compliance.sh" in text, "generated notice marker missing")
    require("不构成法律意见" in text, "legal boundary statement missing")
    require("嵌入组件人工复核" in text, "embedded audit section missing")
    for coord in by_coordinate:
        require(f"| `{coord}` |" in text, f"notices table missing {coord}")
    for item in by_coordinate.values():
        for license_entry in item["licenses"]:
            require(
                f"[`{license_entry['id']}`]({license_entry['url']})" in text,
                f"notices missing license link for {item['coordinate']}",
            )
    validate_sensitive_text(path, text)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--sbom", type=Path, required=True)
    parser.add_argument("--inventory", type=Path, required=True)
    parser.add_argument("--notices", type=Path, required=True)
    args = parser.parse_args()

    sbom = load_json(args.sbom)
    inventory = load_json(args.inventory)
    notices = args.notices.read_text(encoding="utf-8")

    sbom_components = validate_sbom(sbom, args.sbom)
    by_coordinate = validate_inventory(inventory, sbom, sbom_components, args.inventory)
    validate_notices(notices, by_coordinate, args.notices)

    summary = inventory["summary"]
    print(
        "Compliance validation passed: "
        f"{summary['totalComponents']} components "
        f"({summary['directComponents']} direct, {summary['transitiveComponents']} transitive), "
        f"{len(inventory['reviewItems'])} review items, "
        f"{len(inventory['embeddedAudit'])} embedded audits."
    )


if __name__ == "__main__":
    main()
