#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
EXPECTED_TRIVY_VERSION="0.76.2"
MODE="write"
IMAGE_REF=""

usage() {
  cat >&2 <<'EOF'
usage: ./scripts/generate-image-sbom.sh [--check] IMAGE_REF

Generate deterministic CycloneDX image SBOM and license inventory artifacts
under docs/compliance/images from an existing local Docker image.

  --check   generate into a temporary directory and compare with committed files
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --check)
      if [[ "$MODE" == "check" ]]; then
        usage
        exit 2
      fi
      MODE="check"
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    -*)
      echo "unknown option: $1" >&2
      usage
      exit 2
      ;;
    *)
      if [[ -n "$IMAGE_REF" ]]; then
        echo "only one image reference may be supplied" >&2
        usage
        exit 2
      fi
      IMAGE_REF="$1"
      shift
      ;;
  esac
done

if [[ -z "$IMAGE_REF" ]]; then
  usage
  exit 2
fi

for command_name in docker trivy python3; do
  if ! command -v "$command_name" >/dev/null 2>&1; then
    echo "required command not found: $command_name" >&2
    exit 1
  fi
done

trivy_version="$(trivy --version | awk '/^Version:/ {print $2; exit}')"
if [[ "$trivy_version" != "$EXPECTED_TRIVY_VERSION" ]]; then
  echo "expected Trivy $EXPECTED_TRIVY_VERSION, found ${trivy_version:-unknown}" >&2
  echo "update and review scripts/generate-image-sbom.sh before using another Trivy version" >&2
  exit 1
fi

if ! docker image inspect "$IMAGE_REF" >/dev/null 2>&1; then
  echo "local Docker image not found: $IMAGE_REF" >&2
  echo "build or load the exact candidate image before generating its compliance artifacts" >&2
  exit 1
fi

image_id="$(docker image inspect "$IMAGE_REF" --format '{{.Id}}')"
image_created_raw="$(docker image inspect "$IMAGE_REF" --format '{{.Created}}')"
image_size="$(docker image inspect "$IMAGE_REF" --format '{{.Size}}')"
image_os="$(docker image inspect "$IMAGE_REF" --format '{{.Os}}')"
image_arch="$(docker image inspect "$IMAGE_REF" --format '{{.Architecture}}')"
image_variant="$(docker image inspect "$IMAGE_REF" --format '{{.Variant}}')"

if [[ ! "$image_id" =~ ^sha256:[0-9a-f]{64}$ ]]; then
  echo "unexpected Docker image ID: $image_id" >&2
  exit 1
fi

mkdir -p "$ROOT/target"
WORK_DIR="$(mktemp -d "$ROOT/target/image-sbom.XXXXXX")"
CONTAINER_ID=""
cleanup() {
  if [[ -n "$CONTAINER_ID" ]]; then
    docker rm -f "$CONTAINER_ID" >/dev/null 2>&1 || true
  fi
  rm -rf "$WORK_DIR"
}
trap cleanup EXIT

CONTAINER_ID="$(docker create "$IMAGE_REF")"
docker cp "$CONTAINER_ID:/app/application.jar" "$WORK_DIR/application.jar"
docker cp "$CONTAINER_ID:/usr/bin/pebble" "$WORK_DIR/pebble"
docker cp "$CONTAINER_ID:/opt/java/openjdk/release" "$WORK_DIR/java-release"
docker rm -f "$CONTAINER_ID" >/dev/null
CONTAINER_ID=""

existing_sbom="$ROOT/docs/compliance/images/sbom.cdx.json"
epoch="${SOURCE_DATE_EPOCH:-}"
if [[ -z "$epoch" && "$MODE" == "check" ]]; then
  if [[ ! -f "$existing_sbom" ]]; then
    echo "missing $existing_sbom; run $0 $IMAGE_REF first" >&2
    exit 1
  fi
  epoch="$(
    python3 - "$existing_sbom" <<'PY'
import json
import sys
from datetime import datetime, timezone

timestamp = json.load(open(sys.argv[1], encoding="utf-8"))["metadata"]["timestamp"]
parsed = datetime.strptime(timestamp, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
print(int(parsed.timestamp()))
PY
  )"
elif [[ -z "$epoch" ]]; then
  epoch="$(git -C "$ROOT" log -1 --format=%ct -- Dockerfile pom.xml src/main .dockerignore .mvn mvnw 2>/dev/null || true)"
  if [[ -z "$epoch" && -f "$existing_sbom" ]]; then
    epoch="$(
      python3 - "$existing_sbom" <<'PY'
import json
import sys
from datetime import datetime, timezone

timestamp = json.load(open(sys.argv[1], encoding="utf-8"))["metadata"]["timestamp"]
parsed = datetime.strptime(timestamp, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
print(int(parsed.timestamp()))
PY
    )"
  fi
fi
if [[ ! "$epoch" =~ ^[0-9]+$ ]]; then
  echo "SOURCE_DATE_EPOCH must be Unix seconds, or run in a Git checkout with image inputs" >&2
  exit 1
fi
timestamp="$(
  python3 - "$epoch" <<'PY'
from datetime import datetime, timezone
import sys

print(datetime.fromtimestamp(int(sys.argv[1]), tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"))
PY
)"

if [[ "$MODE" == "check" ]]; then
  OUT_DIR="$WORK_DIR/out"
  mkdir -p "$OUT_DIR"
else
  OUT_DIR="$ROOT/docs/compliance/images"
  mkdir -p "$OUT_DIR"
fi

if ! trivy image \
  --quiet \
  --disable-telemetry \
  --skip-version-check \
  --skip-db-update \
  --skip-java-db-update \
  --offline-scan \
  --config '' \
  --ignorefile '' \
  --scanners license \
  --license-full \
  --format cyclonedx \
  --output "$WORK_DIR/raw.cdx.json" \
  "$IMAGE_REF"; then
  echo "trivy failed. A populated local Java index database is required; see docs/compliance/images/README.md." >&2
  exit 1
fi

python3 - \
  "$WORK_DIR/raw.cdx.json" \
  "$ROOT/docs/compliance/sbom.cdx.json" \
  "$ROOT/docs/compliance/dependency-licenses.json" \
  "$WORK_DIR/application.jar" \
  "$WORK_DIR/pebble" \
  "$WORK_DIR/java-release" \
  "$OUT_DIR" \
  "$IMAGE_REF" \
  "$image_id" \
  "$image_created_raw" \
  "$image_size" \
  "$image_os" \
  "$image_arch" \
  "$image_variant" \
  "$timestamp" \
  "$trivy_version" <<'PY'
from __future__ import annotations

import copy
import hashlib
import json
import re
import sys
import zipfile
from collections import Counter, defaultdict
from datetime import datetime, timezone
from pathlib import Path
from typing import Any
from urllib.parse import parse_qsl, quote, urlencode

(
    raw_sbom_path,
    maven_sbom_path,
    maven_inventory_path,
    application_jar_path,
    pebble_path,
    java_release_path,
    output_dir,
    image_ref,
    image_id,
    image_created_raw,
    image_size_raw,
    image_os,
    image_arch,
    image_variant,
    timestamp,
    trivy_version,
) = sys.argv[1:]

CLASS_ORDER = {
    "os-release": 0,
    "java-runtime": 1,
    "unmanaged-binary": 2,
    "os-package": 3,
    "maven-runtime": 4,
    "go-module": 5,
}
FORBIDDEN_TEXT_PATTERNS = [
    re.compile(r"/Users/"),
    re.compile(r"/private/tmp"),
    re.compile(r"file://"),
    re.compile(r"-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----"),
    re.compile(r"\bgh[pousr]_[A-Za-z0-9]{20,}\b"),
    re.compile(r"\bsk-[A-Za-z0-9]{20,}\b"),
]

EXCLUDED_EMBEDDED_METADATA = {
    (
        "com.github.stephenc.jcip:jcip-annotations:1.0-1",
        "app/application.jar/BOOT-INF/lib/nimbus-jose-jwt-10.9.1.jar",
    ): "net/jcip/annotations/",
    (
        "com.google.code.gson:gson:2.13.1",
        "app/application.jar/BOOT-INF/lib/nimbus-jose-jwt-10.9.1.jar",
    ): "com/google/gson/",
}

MANUAL_OS_LICENSES = {
    ("libcrypt1", "1:4.5.1-1"): {
        "licenses": [{"license": {"id": "LGPL-2.1-or-later"}}],
        "evidence": (
            "/usr/share/doc/libcrypt1/copyright 声明 libxcrypt 整体采用 "
            "LGPL-2.1-or-later，并逐文件列出其他许可证；对外分发前仍需保留该版权文件及适用声明。"
        ),
    },
    ("libgcc-s1", "16-20260322-1ubuntu1"): {
        "licenses": [{"expression": "GPL-3.0-or-later WITH GCC-exception-3.1"}],
        "evidence": (
            "/usr/share/doc/gcc-16-base/copyright 明确 GCC 运行时库采用 "
            "GPL-3.0-or-later WITH GCC-exception-3.1。"
        ),
    },
    ("libstdc++6", "16-20260322-1ubuntu1"): {
        "licenses": [{"expression": "GPL-3.0-or-later WITH GCC-exception-3.1"}],
        "evidence": (
            "/usr/share/doc/gcc-16-base/copyright 明确 GCC 运行时库采用 "
            "GPL-3.0-or-later WITH GCC-exception-3.1。"
        ),
    },
}


def fail(message: str) -> None:
    raise SystemExit(f"image SBOM generation failed: {message}")


def require(condition: bool, message: str) -> None:
    if not condition:
        fail(message)


def load_json(path: str) -> dict[str, Any]:
    return json.loads(Path(path).read_text(encoding="utf-8"))


def properties_dict(component: dict[str, Any]) -> dict[str, str]:
    return {
        item["name"]: item.get("value", "")
        for item in component.get("properties", [])
        if isinstance(item, dict) and isinstance(item.get("name"), str)
    }


def property_value(component: dict[str, Any], name: str) -> str:
    for item in component.get("properties", []):
        if item.get("name") == name:
            return item.get("value", "")
    return ""


def set_property(component: dict[str, Any], name: str, value: str) -> None:
    properties = component.setdefault("properties", [])
    for item in properties:
        if item.get("name") == name:
            item["value"] = value
            return
    properties.append({"name": name, "value": value})


def file_hashes(path: Path) -> dict[str, str]:
    sha1 = hashlib.sha1()
    sha256 = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            sha1.update(chunk)
            sha256.update(chunk)
    return {"SHA-1": sha1.hexdigest(), "SHA-256": sha256.hexdigest()}


def stream_hashes(stream: Any) -> dict[str, str]:
    sha1 = hashlib.sha1()
    sha256 = hashlib.sha256()
    for chunk in iter(lambda: stream.read(1024 * 1024), b""):
        sha1.update(chunk)
        sha256.update(chunk)
    return {"SHA-1": sha1.hexdigest(), "SHA-256": sha256.hexdigest()}


def canonical_license(entry: dict[str, Any]) -> dict[str, Any]:
    require(isinstance(entry, dict), "license entry is not an object")
    if "expression" in entry:
        value = entry["expression"]
        require(isinstance(value, str) and bool(value), "license expression is empty")
        return {"expression": value}
    license_obj = entry.get("license")
    require(isinstance(license_obj, dict), "license object is missing")
    result: dict[str, str] = {}
    for key in ("id", "name", "url"):
        value = license_obj.get(key)
        if value is not None:
            require(isinstance(value, str) and bool(value), f"invalid license field {key}")
            result[key] = value
    require("id" in result or "name" in result, "license has neither id nor name")
    return {"license": result}


def license_sort_key(entry: dict[str, Any]) -> tuple[int, str]:
    if "expression" in entry:
        return (0, entry["expression"])
    license_obj = entry["license"]
    if "id" in license_obj:
        return (1, license_obj["id"])
    return (2, license_obj["name"])


def normalize_licenses(entries: list[dict[str, Any]]) -> list[dict[str, Any]]:
    unique: dict[tuple[str, ...], dict[str, Any]] = {}
    for raw_entry in entries:
        entry = canonical_license(raw_entry)
        if "expression" in entry:
            key = ("expression", entry["expression"])
        else:
            license_obj = entry["license"]
            key = (
                "license",
                license_obj.get("id", ""),
                license_obj.get("name", ""),
                license_obj.get("url", ""),
            )
        unique[key] = entry
    result = sorted(unique.values(), key=license_sort_key)
    require(
        len(result) <= 1 or all("license" in item for item in result),
        "CycloneDX license expressions cannot be mixed with license objects",
    )
    return result


def license_label(entry: dict[str, Any]) -> str:
    if "expression" in entry:
        return entry["expression"]
    license_obj = entry["license"]
    return license_obj.get("id") or license_obj["name"]


def coordinate(component: dict[str, Any]) -> str:
    return f"{component['group']}:{component['name']}:{component['version']}"


def normalize_timestamp(value: str) -> str:
    parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    return parsed.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def aggregate_dependencies(
    raw_dependencies: list[dict[str, Any]],
    ref_map: dict[str, str],
    ignored_raw_refs: set[str],
    allowed_refs: set[str],
    root_ref: str,
    added_dependency_refs: list[str],
) -> list[dict[str, Any]]:
    mapped: dict[str, set[str]] = {}
    for dependency in raw_dependencies:
        source = ref_map.get(dependency["ref"])
        if source is None:
            continue
        require(source in allowed_refs, f"dependency source outside component set: {source}")
        targets = mapped.setdefault(source, set())
        for raw_target in dependency.get("dependsOn", []):
            if raw_target in ignored_raw_refs:
                continue
            target = ref_map.get(raw_target)
            require(target is not None, f"unmapped dependency target: {raw_target}")
            require(target in allowed_refs, f"dependency target outside component set: {target}")
            targets.add(target)
    for added_ref in added_dependency_refs:
        require(added_ref in allowed_refs, f"added dependency ref missing: {added_ref}")
        mapped.setdefault(added_ref, set())
        mapped[root_ref].add(added_ref)
    require(set(mapped) == allowed_refs, "dependency graph does not cover every component and root")
    result = []
    for source in sorted(mapped):
        targets = sorted(mapped[source])
        require(source not in targets, f"self dependency for {source}")
        result.append({"ref": source, "dependsOn": targets})
    return result


def parse_java_release(text: str) -> dict[str, str]:
    fields: dict[str, str] = {}
    for raw_line in text.splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        require("=" in line, f"unexpected java release line: {line!r}")
        key, raw_value = line.split("=", 1)
        value = raw_value.strip()
        if len(value) >= 2 and value[0] == value[-1] == '"':
            value = json.loads(value)
        fields[key.strip()] = value
    return fields


def validate_sensitive_text(name: str, text: str) -> None:
    for pattern in FORBIDDEN_TEXT_PATTERNS:
        match = pattern.search(text)
        require(match is None, f"{name} contains forbidden pattern {pattern.pattern!r}")


raw_sbom = load_json(raw_sbom_path)
maven_sbom = load_json(maven_sbom_path)
maven_inventory = load_json(maven_inventory_path)

require(raw_sbom.get("bomFormat") == "CycloneDX", "raw scan is not CycloneDX")
require(raw_sbom.get("specVersion") == "1.7", "unexpected raw CycloneDX spec version")
raw_components = raw_sbom.get("components", [])
require(bool(raw_components), "raw scan contains no components")

application_jar = Path(application_jar_path)
pebble_binary = Path(pebble_path)
application_hashes = file_hashes(application_jar)
pebble_hashes = file_hashes(pebble_binary)

boot_jar_hashes: dict[str, dict[str, str]] = {}
nested_jars: dict[str, list[str]] = {}
with zipfile.ZipFile(application_jar) as outer_zip:
    for info in outer_zip.infolist():
        if not info.filename.startswith("BOOT-INF/lib/") or not info.filename.endswith(".jar"):
            continue
        base = info.filename.split("/")[-1]
        require(base not in boot_jar_hashes, f"duplicate nested jar basename: {base}")
        with outer_zip.open(info) as stream:
            boot_jar_hashes["app/application.jar/" + info.filename] = stream_hashes(stream)
    for excluded in EXCLUDED_EMBEDDED_METADATA:
        archive_path = excluded[1]
        if archive_path not in nested_jars:
            member_path = archive_path.removeprefix("app/application.jar/")
            require(member_path in outer_zip.namelist(), f"embedded archive missing: {archive_path}")
            with zipfile.ZipFile(outer_zip.open(member_path)) as embedded:
                nested_jars[archive_path] = embedded.namelist()

require(len(boot_jar_hashes) == 136, f"unexpected BOOT-INF/lib jar count: {len(boot_jar_hashes)}")

maven_sbom_components: dict[str, dict[str, Any]] = {}
maven_sbom_hashes: dict[str, dict[str, str]] = {}
for component in maven_sbom.get("components", []):
    coord = f"{component['group']}:{component['name']}:{component['version']}"
    require(coord not in maven_sbom_components, f"duplicate Maven SBOM coordinate: {coord}")
    maven_sbom_components[coord] = component
    maven_sbom_hashes[coord] = {
        item["alg"]: item["content"]
        for item in component.get("hashes", [])
        if item.get("alg") and item.get("content")
    }

maven_inventory_components = {
    component["coordinate"]: component for component in maven_inventory.get("components", [])
}

raw_root = copy.deepcopy(raw_sbom["metadata"]["component"])
raw_root_ref = raw_root["bom-ref"]
raw_ref_count = len({component["bom-ref"] for component in raw_components})
require(raw_ref_count == len(raw_components), "raw scan has duplicate component references")

raw_maven_by_key: dict[tuple[str, str], dict[str, Any]] = {}
for component in raw_components:
    if not (component.get("purl") or "").startswith("pkg:maven/"):
        continue
    key = (coordinate(component), property_value(component, "aquasecurity:trivy:FilePath"))
    require(key not in raw_maven_by_key, f"duplicate raw Maven entry: {key}")
    raw_maven_by_key[key] = component

excluded_keys: set[tuple[str, str]] = set()
normalizations: list[dict[str, Any]] = []
nimbus_path = "app/application.jar/BOOT-INF/lib/nimbus-jose-jwt-10.9.1.jar"
nimbus_hashes = boot_jar_hashes.get(nimbus_path)
require(nimbus_hashes is not None, "Nimbus JOSE+JWT archive missing")
for (coord, archive_path), missing_class_prefix in EXCLUDED_EMBEDDED_METADATA.items():
    raw_component = raw_maven_by_key.get((coord, archive_path))
    require(raw_component is not None, f"expected embedded metadata entry missing: {coord}")
    raw_sha1 = next(
        (
            item["content"]
            for item in raw_component.get("hashes", [])
            if item.get("alg") == "SHA-1"
        ),
        "",
    )
    require(
        raw_sha1 == nimbus_hashes["SHA-1"],
        f"embedded metadata hash differs from host jar for {coord}",
    )
    class_entries = [
        entry
        for entry in nested_jars[archive_path]
        if entry.startswith(missing_class_prefix) and entry.endswith(".class")
    ]
    require(
        not class_entries,
        f"excluded entry {coord} unexpectedly contains classes under {missing_class_prefix}",
    )
    excluded_keys.add((coord, archive_path))
    normalizations.append(
        {
            "kind": "excluded-embedded-maven-metadata",
            "component": coord,
            "archive": archive_path,
            "sha1": raw_sha1,
            "evidence": (
                f"与宿主 nimbus-jose-jwt jar 共享完全相同的 SHA-1；归档内不存在 "
                f"{missing_class_prefix}**/*.class，判断为嵌入的 Maven POM 元数据而非独立打包制品。"
            ),
        }
    )

kept_raw_components = [
    copy.deepcopy(component)
    for component in raw_components
    if not (
        (component.get("purl") or "").startswith("pkg:maven/")
        and (
            coordinate(component),
            property_value(component, "aquasecurity:trivy:FilePath"),
        )
        in excluded_keys
    )
]
excluded_raw_refs = {
    component["bom-ref"]
    for component in raw_components
    if (component.get("purl") or "").startswith("pkg:maven/")
    and (
        coordinate(component),
        property_value(component, "aquasecurity:trivy:FilePath"),
    )
    in excluded_keys
}

okio_raw = raw_maven_by_key.get(
    ("com.squareup.okio:okio:3.5.0", "app/application.jar/BOOT-INF/lib/okio-3.6.0.jar")
)
require(okio_raw is not None, "expected Okio metadata entry missing")
okio_expected_sha1 = "8bf9683c80762d7dd47db12b68e99abea2a7ae05"
okio_actual_sha1 = next(
    (
        item["content"]
        for item in okio_raw.get("hashes", [])
        if item.get("alg") == "SHA-1"
    ),
    "",
)
require(okio_actual_sha1 == okio_expected_sha1, "unexpected Okio archive SHA-1")
require(
    maven_sbom_hashes.get("com.squareup.okio:okio:3.6.0", {}).get("SHA-1")
    == okio_expected_sha1,
    "Maven SBOM does not corroborate Okio 3.6.0 SHA-1",
)
normalized_ref_aliases: dict[str, str] = {}
for component in kept_raw_components:
    if component.get("bom-ref") == okio_raw.get("bom-ref"):
        previous_ref = component["bom-ref"]
        component["version"] = "3.6.0"
        component["purl"] = "pkg:maven/com.squareup.okio/okio@3.6.0"
        component["bom-ref"] = component["purl"]
        normalized_ref_aliases[previous_ref] = component["bom-ref"]
        set_property(component, "platform.image.normalizedFrom", "com.squareup.okio:okio:3.5.0")
normalizations.append(
    {
        "kind": "corrected-maven-coordinate",
        "raw": "com.squareup.okio:okio:3.5.0",
        "normalized": "com.squareup.okio:okio:3.6.0",
        "archive": "app/application.jar/BOOT-INF/lib/okio-3.6.0.jar",
        "sha1": okio_expected_sha1,
        "evidence": (
            "归档文件名与 SHA-1 均对应 Maven 依赖清单中的 com.squareup.okio:okio:3.6.0；"
            "Trivy 0.76.2 将该 SHA-1 误标为 3.5.0。"
        ),
    }
)

license_enrichments: list[dict[str, Any]] = []
maven_license_differences: list[dict[str, Any]] = []
matched_maven_sbom = 0
boot_repackage_components: list[dict[str, str]] = []

for component in kept_raw_components:
    purl = component.get("purl") or ""
    if not purl.startswith("pkg:maven/"):
        continue
    coord = coordinate(component)
    file_path = property_value(component, "aquasecurity:trivy:FilePath")
    raw_licenses = normalize_licenses(component.get("licenses", []))
    raw_labels = sorted(license_label(item) for item in raw_licenses)
    is_root_application = file_path == "app/application.jar"
    if is_root_application:
        raw_sha1 = next(
            (
                item["content"]
                for item in component.get("hashes", [])
                if item.get("alg") == "SHA-1"
            ),
            "",
        )
        require(raw_sha1 == application_hashes["SHA-1"], "application jar SHA-1 mismatch")
        component["hashes"] = [
            {"alg": "SHA-256", "content": application_hashes["SHA-256"]},
            {"alg": "SHA-1", "content": application_hashes["SHA-1"]},
        ]
    else:
        require(
            file_path.startswith("app/application.jar/BOOT-INF/lib/"),
            f"unexpected Maven component path for {coord}: {file_path}",
        )
        actual_hashes = boot_jar_hashes.get(file_path)
        require(actual_hashes is not None, f"nested jar missing for {coord}: {file_path}")
        basename = file_path.split("/")[-1]
        require(
            basename == f"{component['name']}-{component['version']}.jar",
            f"archive filename does not match normalized coordinate: {basename} vs {coord}",
        )
        raw_sha1 = next(
            (
                item["content"]
                for item in component.get("hashes", [])
                if item.get("alg") == "SHA-1"
            ),
            "",
        )
        require(raw_sha1 == actual_hashes["SHA-1"], f"nested jar SHA-1 mismatch for {coord}")
        component["hashes"] = [
            {"alg": "SHA-256", "content": actual_hashes["SHA-256"]},
            {"alg": "SHA-1", "content": actual_hashes["SHA-1"]},
        ]
        sbom_hashes = maven_sbom_hashes.get(coord)
        if sbom_hashes is None:
            require(
                coord == "org.springframework.boot:spring-boot-jarmode-tools:4.2.1",
                f"runtime jar absent from Maven SBOM needs explicit review: {coord}",
            )
            require(
                raw_labels == ["Apache-2.0"],
                "Spring Boot repackage tool license changed and needs review",
            )
            boot_repackage_components.append(
                {
                    "component": coord,
                    "reason": "由 Spring Boot repackage 加入 BOOT-INF/lib，不是 pom.xml 声明的 Maven 依赖",
                }
            )
        else:
            require(
                sbom_hashes.get("SHA-1") == actual_hashes["SHA-1"]
                and sbom_hashes.get("SHA-256") == actual_hashes["SHA-256"],
                f"image jar hashes differ from Maven SBOM for {coord}",
            )
            matched_maven_sbom += 1
            inventory_component = maven_inventory_components.get(coord)
            require(
                inventory_component is not None,
                f"Maven license inventory missing runtime component: {coord}",
            )
            inventory_labels = sorted(
                item["id"] for item in inventory_component.get("licenses", [])
            )
            if raw_labels and raw_labels != inventory_labels:
                maven_license_differences.append(
                    {
                        "component": coord,
                        "trivyLicenses": raw_labels,
                        "mavenInventoryLicenses": inventory_labels,
                    }
                )

    if not raw_licenses:
        inventory_component = maven_inventory_components.get(coord)
        require(inventory_component is not None, f"no license metadata or inventory entry for {coord}")
        enriched = normalize_licenses(
            [{"license": {"id": item["id"]}} for item in inventory_component["licenses"]]
        )
        require(bool(enriched), f"inventory entry has no licenses for {coord}")
        component["licenses"] = enriched
        license_enrichments.append(
            {
                "component": coord,
                "source": "docs/compliance/dependency-licenses.json",
                "licenses": [license_label(item) for item in enriched],
                "evidence": "最终运行 jar 的 SHA-256 与已审计 Maven 依赖 SBOM 完全一致。",
            }
        )

require(matched_maven_sbom == 135, f"unexpected Maven SBOM match count: {matched_maven_sbom}")
require(len(boot_repackage_components) == 1, "unexpected boot repackage tool count")

java_release = parse_java_release(Path(java_release_path).read_text(encoding="utf-8"))
require(java_release.get("IMPLEMENTOR") == "Eclipse Adoptium", "unexpected Java implementor")
require(java_release.get("IMAGE_TYPE") == "JRE", "expected a JRE runtime image")
java_version = java_release.get("JAVA_RUNTIME_VERSION", "")
require(bool(java_version), "Java runtime version is missing")
java_arch = java_release.get("OS_ARCH", "")
require(bool(java_arch), "Java runtime architecture is missing")
java_purl = (
    f"pkg:generic/eclipse-temurin-jre@{quote(java_version, safe='.-_~')}"
    f"?arch={quote(java_arch, safe='')}"
)
java_runtime_component = {
    "type": "framework",
    "bom-ref": java_purl,
    "supplier": {"name": "Eclipse Adoptium"},
    "name": "eclipse-temurin-jre",
    "version": java_version,
    "description": "Eclipse Temurin JRE bundled in the runtime image",
    "licenses": [{"expression": "GPL-2.0 WITH Classpath-exception-2.0"}],
    "purl": java_purl,
    "properties": [
        {
            "name": "platform.image.componentClass",
            "value": "java-runtime",
        },
        {
            "name": "platform.image.licenseStatus",
            "value": "declared",
        },
        {
            "name": "platform.image.licenseSource",
            "value": "upstream-notice-in-image",
        },
        {
            "name": "platform.image.licenseEvidence",
            "value": "/opt/java/openjdk/NOTICE; /opt/java/openjdk/legal/java.base/ASSEMBLY_EXCEPTION",
        },
        {
            "name": "platform.image.javaRelease",
            "value": json.dumps(
                {
                    "IMPLEMENTOR_VERSION": java_release.get("IMPLEMENTOR_VERSION", ""),
                    "JAVA_VERSION": java_release.get("JAVA_VERSION", ""),
                    "JVM_VARIANT": java_release.get("JVM_VARIANT", ""),
                    "SOURCE_REPO": java_release.get("SOURCE_REPO", ""),
                },
                ensure_ascii=False,
                sort_keys=True,
                separators=(",", ":"),
            ),
        },
    ],
}

java_marker = f"pkg:generic/eclipse-temurin-jre@{quote(java_version, safe='.-_~')}"
kept_raw_components.append(java_runtime_component)

os_packages: list[dict[str, Any]] = []
unknown_components: list[dict[str, Any]] = []
ref_map: dict[str, str] = {}

for component in kept_raw_components:
    raw_bom_ref = component.get("bom-ref") or ""
    purl = component.get("purl") or ""
    component_type = component.get("type")
    if component_type == "operating-system" and not purl:
        component["bom-ref"] = f"platform:image:os:{component['name']}@{component['version']}"
        component_class = "os-release"
        component["licenses"] = []
        set_property(component, "platform.image.licenseStatus", "not-applicable")
        set_property(component, "platform.image.licenseSource", "not-applicable")
    elif component_type == "application" and component.get("name") == "usr/bin/pebble" and not purl:
        component["bom-ref"] = "platform:image:binary:usr-bin-pebble"
        component_class = "unmanaged-binary"
        component["hashes"] = [
            {"alg": "SHA-256", "content": pebble_hashes["SHA-256"]},
            {"alg": "SHA-1", "content": pebble_hashes["SHA-1"]},
        ]
        component["licenses"] = []
        set_property(component, "platform.image.licenseStatus", "unknown")
        set_property(component, "platform.image.licenseSource", "missing")
        unknown_components.append(component)
    elif purl.startswith("pkg:deb/"):
        component_class = "os-package"
        component["bom-ref"] = purl
        os_packages.append(component)
    elif purl.startswith("pkg:maven/"):
        component_class = "maven-runtime"
        component["bom-ref"] = purl
        project = maven_inventory.get("project", {})
        is_root_application = (
            component.get("group") == project.get("groupId")
            and component.get("name") == project.get("artifactId")
            and component.get("version") == project.get("version")
        )
        if is_root_application:
            require(
                any(item == {"license": {"id": "MIT"}} for item in component.get("licenses", [])),
                "root application license must be MIT",
            )
    elif purl.startswith("pkg:golang/"):
        component_class = "go-module"
        component["bom-ref"] = purl
        component["licenses"] = []
        set_property(component, "platform.image.licenseStatus", "unknown")
        set_property(component, "platform.image.licenseSource", "missing")
        unknown_components.append(component)
    elif component is java_runtime_component:
        component_class = "java-runtime"
    else:
        fail(f"unclassified image component: {component.get('name')} {purl}")

    if component_class == "os-package":
        if component.get("licenses"):
            component["licenses"] = normalize_licenses(component["licenses"])
            set_property(component, "platform.image.licenseStatus", "declared")
            set_property(component, "platform.image.licenseSource", "trivy")
    elif component_class not in {"os-release", "unmanaged-binary", "go-module", "java-runtime"}:
        component["licenses"] = normalize_licenses(component.get("licenses", []))
        require(bool(component["licenses"]), f"component has no license metadata: {component['bom-ref']}")
        set_property(component, "platform.image.licenseStatus", "declared")
        set_property(component, "platform.image.licenseSource", "trivy")
    elif component_class == "java-runtime":
        component["licenses"] = normalize_licenses(component["licenses"])

    set_property(component, "platform.image.componentClass", component_class)
    require(bool(raw_bom_ref), f"raw component missing bom-ref: {component.get('name')}")
    ref_map[raw_bom_ref] = component["bom-ref"]

for previous_ref, normalized_ref in normalized_ref_aliases.items():
    require(normalized_ref in ref_map.values(), f"normalized reference target missing: {normalized_ref}")
    ref_map[previous_ref] = normalized_ref

source_groups: dict[tuple[str, str, str, str], list[dict[str, Any]]] = defaultdict(list)
for component in os_packages:
    group_key = (
        property_value(component, "aquasecurity:trivy:SrcName") or component["name"],
        property_value(component, "aquasecurity:trivy:SrcVersion"),
        property_value(component, "aquasecurity:trivy:SrcRelease"),
        property_value(component, "aquasecurity:trivy:SrcEpoch"),
    )
    source_groups[group_key].append(component)

for component in os_packages:
    if component.get("licenses"):
        continue
    if (component["name"], component["version"]) in MANUAL_OS_LICENSES:
        continue
    group_key = (
        property_value(component, "aquasecurity:trivy:SrcName") or component["name"],
        property_value(component, "aquasecurity:trivy:SrcVersion"),
        property_value(component, "aquasecurity:trivy:SrcRelease"),
        property_value(component, "aquasecurity:trivy:SrcEpoch"),
    )
    licensed_siblings = [
        sibling
        for sibling in source_groups[group_key]
        if sibling is not component and sibling.get("licenses")
    ]
    if not licensed_siblings:
        continue
    sibling_license_sets = {
        tuple(license_sort_key(item) for item in sibling["licenses"])
        for sibling in licensed_siblings
    }
    require(
        len(sibling_license_sets) == 1,
        f"same-source sibling licenses disagree for {component['name']}",
    )
    inherited = normalize_licenses(copy.deepcopy(licensed_siblings[0]["licenses"]))
    component["licenses"] = inherited
    set_property(component, "platform.image.licenseStatus", "declared")
    set_property(component, "platform.image.licenseSource", "trivy-same-source")
    sibling_names = sorted(sibling["name"] for sibling in licensed_siblings)
    evidence = (
        f"与同一 Debian 源码包 {group_key[0]} {group_key[1]}-{group_key[2]} 的 "
        f"已识别二进制包 {', '.join(sibling_names)} 共享许可证集合。"
    )
    set_property(component, "platform.image.licenseEvidence", evidence)
    license_enrichments.append(
        {
            "component": component["bom-ref"],
            "source": "trivy-same-source",
            "licenses": [license_label(item) for item in inherited],
            "evidence": evidence,
        }
    )

remaining_missing_os = {
    (component["name"], component["version"])
    for component in os_packages
    if not component.get("licenses")
}
require(
    remaining_missing_os == set(MANUAL_OS_LICENSES),
    f"OS license review set changed: {sorted(remaining_missing_os)}",
)
for component in os_packages:
    key = (component["name"], component["version"])
    if key not in MANUAL_OS_LICENSES:
        continue
    override = MANUAL_OS_LICENSES[key]
    component["licenses"] = normalize_licenses(override["licenses"])
    set_property(component, "platform.image.licenseStatus", "declared")
    set_property(component, "platform.image.licenseSource", "debian-copyright-review")
    set_property(component, "platform.image.licenseEvidence", override["evidence"])
    license_enrichments.append(
        {
            "component": component["bom-ref"],
            "source": "debian-copyright-review",
            "licenses": [license_label(item) for item in component["licenses"]],
            "evidence": override["evidence"],
        }
    )

for component in os_packages:
    require(component.get("licenses"), f"OS package still lacks license metadata: {component['name']}")

license_enrichments.insert(
    0,
    {
        "component": java_runtime_component["bom-ref"],
        "source": "upstream-notice-in-image",
        "licenses": ["GPL-2.0 WITH Classpath-exception-2.0"],
        "evidence": (
            "/opt/java/openjdk/release 标识 Eclipse Adoptium Temurin JRE；"
            "/opt/java/openjdk/NOTICE 声明 SPDX-License-Identifier: "
            "GPL-2.0 WITH Classpath-exception-2.0。"
        ),
    },
)

raw_root_purl = raw_root.get("purl", "")
base_purl, separator, raw_query = raw_root_purl.partition("?")
require("@" in base_purl and base_purl.rsplit("@", 1)[1] == image_id, "raw root digest mismatch")
query_pairs = [
    (key, value)
    for key, value in parse_qsl(raw_query, keep_blank_values=True)
    if key not in {"repository_url"}
]
root_purl = base_purl + (f"?{urlencode(query_pairs)}" if separator and query_pairs else "")
root_created = normalize_timestamp(image_created_raw)
root_component = copy.deepcopy(raw_root)
root_component["name"] = image_ref
root_component["purl"] = root_purl
root_component["bom-ref"] = root_purl
root_properties = []
for item in root_component.get("properties", []):
    if item.get("name") == "aquasecurity:trivy:RepoDigest":
        continue
    root_properties.append(item)
root_component["properties"] = root_properties
root_ref = root_purl
ref_map[raw_root_ref] = root_ref

set_property(root_component, "platform.image.localId", image_id)
set_property(root_component, "platform.image.created", root_created)
set_property(root_component, "platform.image.sizeBytes", str(int(image_size_raw)))
set_property(root_component, "platform.image.os", image_os)
set_property(root_component, "platform.image.architecture", image_arch)
if image_variant:
    set_property(root_component, "platform.image.variant", image_variant)

components: list[dict[str, Any]] = kept_raw_components
component_by_ref = {component["bom-ref"]: component for component in components}
require(len(component_by_ref) == len(components), "duplicate normalized component bom-ref")
allowed_refs = set(component_by_ref) | {root_ref}
dependencies = aggregate_dependencies(
    raw_sbom.get("dependencies", []),
    ref_map,
    excluded_raw_refs,
    allowed_refs,
    root_ref,
    [java_runtime_component["bom-ref"]],
)

for component in components:
    if "licenses" in component:
        component["licenses"] = normalize_licenses(component["licenses"])
    if "hashes" in component:
        hash_order = {"SHA-256": 0, "SHA-1": 1}
        unique_hashes = {
            (item["alg"], item["content"]): item
            for item in component["hashes"]
            if item.get("alg") and item.get("content")
        }
        component["hashes"] = sorted(
            unique_hashes.values(),
            key=lambda item: (hash_order.get(item["alg"], 99), item["alg"]),
        )
    if "properties" in component:
        unique_properties = {
            (item["name"], item.get("value", "")): {
                "name": item["name"],
                "value": item.get("value", ""),
            }
            for item in component["properties"]
            if item.get("name")
        }
        component["properties"] = sorted(
            unique_properties.values(), key=lambda item: (item["name"], item["value"])
        )

unique_root_properties = {
    (item["name"], item.get("value", "")): {
        "name": item["name"],
        "value": item.get("value", ""),
    }
    for item in root_component.get("properties", [])
    if item.get("name")
}
root_component["properties"] = sorted(
    unique_root_properties.values(), key=lambda item: (item["name"], item["value"])
)

components.sort(
    key=lambda component: (
        CLASS_ORDER[property_value(component, "platform.image.componentClass")],
        component["bom-ref"],
    )
)

license_status_counts: Counter[str] = Counter()
component_class_counts: Counter[str] = Counter()
license_counts: Counter[str] = Counter()
inventory_components: list[dict[str, Any]] = []
review_items: list[dict[str, Any]] = []

for component in components:
    component_class = property_value(component, "platform.image.componentClass")
    component_class_counts[component_class] += 1
    licenses = component.get("licenses", [])
    labels = sorted({license_label(item) for item in licenses})
    for label in labels:
        license_counts[label] += 1
    if component_class == "os-release":
        status = "not-applicable"
    elif labels:
        status = "declared"
    else:
        status = "unknown"
        review_items.append(
            {
                "component": component["bom-ref"],
                "componentClass": component_class,
                "status": "unknown-license",
                "reason": (
                    "镜像中该制品由未受 dpkg 管理的 Go 二进制或其内嵌模块组成，"
                    "Trivy 与镜像内文件未提供可核验的许可证元数据。"
                ),
                "nextAction": "对外分发前按精确版本核对上游许可证、版权文件和通知义务。",
            }
        )
    license_status_counts[status] += 1

    inventory_component: dict[str, Any] = {
        "bomRef": component["bom-ref"],
        "type": component["type"],
        "componentClass": component_class,
        "name": component["name"],
        "licenseStatus": status,
        "licenseSource": property_value(component, "platform.image.licenseSource"),
        "licenses": labels,
    }
    if component.get("group"):
        inventory_component["group"] = component["group"]
    if component.get("version"):
        inventory_component["version"] = component["version"]
    if component.get("purl"):
        inventory_component["purl"] = component["purl"]
    file_path = property_value(component, "aquasecurity:trivy:FilePath")
    if file_path:
        inventory_component["imagePath"] = file_path
    hashes = {
        item["alg"]: item["content"] for item in component.get("hashes", [])
    }
    if "SHA-1" in hashes:
        inventory_component["sha1"] = hashes["SHA-1"]
    if "SHA-256" in hashes:
        inventory_component["sha256"] = hashes["SHA-256"]
    evidence = property_value(component, "platform.image.licenseEvidence")
    if evidence:
        inventory_component["licenseEvidence"] = evidence
    inventory_components.append(inventory_component)

require(len(components) == 257, f"unexpected normalized component count: {len(components)}")
require(
    component_class_counts
    == Counter(
        {
            "os-release": 1,
            "java-runtime": 1,
            "unmanaged-binary": 1,
            "os-package": 106,
            "maven-runtime": 137,
            "go-module": 11,
        }
    ),
    f"unexpected component class counts: {dict(component_class_counts)}",
)
require(
    license_status_counts
    == Counter({"declared": 244, "unknown": 12, "not-applicable": 1}),
    f"unexpected license status counts: {dict(license_status_counts)}",
)
require(len(review_items) == 12, "unexpected review item count")

sbom = {
    "$schema": raw_sbom["$schema"],
    "bomFormat": "CycloneDX",
    "specVersion": "1.7",
    "version": 1,
    "metadata": {
        "timestamp": timestamp,
        "lifecycles": [{"phase": "build"}],
        "tools": raw_sbom["metadata"]["tools"],
        "component": root_component,
    },
    "components": components,
    "dependencies": dependencies,
}

inventory = {
    "schemaVersion": 1,
    "snapshotTimestamp": timestamp,
    "image": {
        "reference": image_ref,
        "localId": image_id,
        "os": image_os,
        "architecture": image_arch,
        "variant": image_variant or None,
        "created": root_created,
        "sizeBytes": int(image_size_raw),
        "rootPurl": root_purl,
        "applicationJarSha1": application_hashes["SHA-1"],
        "applicationJarSha256": application_hashes["SHA-256"],
    },
    "generator": {
        "script": "scripts/generate-image-sbom.sh",
        "trivyVersion": trivy_version,
        "scanners": ["license"],
        "licenseFull": True,
        "sbomSchemaVersion": "1.7",
        "serialNumberIncluded": False,
        "timestampSource": "SOURCE_DATE_EPOCH or latest commit touching image inputs",
    },
    "scope": {
        "included": [
            "Ubuntu 26.04 dpkg packages",
            "Eclipse Temurin JRE and image-internal legal notices",
            "application jar and nested BOOT-INF/lib Maven artifacts",
            "unmanaged pebble binary and Go module metadata extracted from it",
        ],
        "excluded": [
            "registry publication digest (no registry push performed)",
            "fresh vulnerability scan and remediation verification",
            "external PostgreSQL/ClamAV services and runtime-loaded model or IdP services",
            "external legal advice",
        ],
    },
    "summary": {
        "rawTrivyComponents": len(raw_components),
        "excludedEmbeddedMetadataEntries": len(excluded_keys),
        "addedRuntimeComponents": 1,
        "totalComponents": len(components),
        "componentClassCounts": {
            key: component_class_counts[key] for key in sorted(component_class_counts)
        },
        "licenseStatusCounts": {
            key: license_status_counts[key] for key in sorted(license_status_counts)
        },
        "componentsWithLicense": license_status_counts["declared"],
        "componentsWithoutVerifiableLicense": license_status_counts["unknown"],
        "licenseCounts": dict(sorted(license_counts.items())),
    },
    "normalizations": normalizations,
    "licenseEnrichments": sorted(
        license_enrichments, key=lambda item: (item["source"], item["component"])
    ),
    "mavenCrossCheck": {
        "runtimeBootJarEntries": len(boot_jar_hashes),
        "matchedMavenSbomBySha1AndSha256": matched_maven_sbom,
        "bootRepackageToolJars": boot_repackage_components,
        "rootApplicationJar": {
            "component": coordinate(
                next(
                    component
                    for component in components
                    if property_value(component, "aquasecurity:trivy:FilePath")
                    == "app/application.jar"
                )
            ),
            "sha1": application_hashes["SHA-1"],
            "sha256": application_hashes["SHA-256"],
        },
        "licenseDifferencesBetweenTrivyAndMavenInventory": sorted(
            maven_license_differences, key=lambda item: item["component"]
        ),
    },
    "limitations": [
        "本次仅执行许可证与成分发现，未执行漏洞扫描，不得据此声明镜像无已知漏洞。",
        "Trivy 结果来自包元数据、归档内容和许可证文本识别，不替代针对具体分发方式的法律意见。",
        "基础镜像标签未固定为 registry digest；本证明绑定本次构建产物的本地 image ID、SHA-256 与层摘要。",
        "Pebble 二进制和 11 个 Go 模块缺少镜像内可核验许可证，对外分发前必须完成上游复核。",
    ],
    "reviewItems": sorted(review_items, key=lambda item: item["component"]),
    "components": sorted(inventory_components, key=lambda item: item["bomRef"]),
}

sbom_text = json.dumps(sbom, ensure_ascii=False, indent=2) + "\n"
inventory_text = json.dumps(inventory, ensure_ascii=False, indent=2) + "\n"
validate_sensitive_text("sbom.cdx.json", sbom_text)
validate_sensitive_text("image-licenses.json", inventory_text)

out = Path(output_dir)
(out / "sbom.cdx.json").write_text(sbom_text, encoding="utf-8")
(out / "image-licenses.json").write_text(inventory_text, encoding="utf-8")

print(
    "image SBOM generated: "
    f"{len(components)} components, "
    f"{license_status_counts['declared']} with licenses, "
    f"{license_status_counts['unknown']} unknown, "
    f"{license_status_counts['not-applicable']} not applicable"
)
PY

if [[ "$MODE" == "check" ]]; then
  mismatch=0
  for relative in sbom.cdx.json image-licenses.json; do
    committed="$ROOT/docs/compliance/images/$relative"
    generated="$OUT_DIR/$relative"
    if [[ ! -f "$committed" ]]; then
      echo "missing committed image compliance artifact: docs/compliance/images/$relative" >&2
      mismatch=1
      continue
    fi
    if ! cmp -s "$committed" "$generated"; then
      echo "image compliance artifact differs from committed copy: docs/compliance/images/$relative" >&2
      diff -u "$committed" "$generated" | head -n 120 || true
      mismatch=1
    fi
  done
  if [[ "$mismatch" -ne 0 ]]; then
    echo "run ./scripts/generate-image-sbom.sh $IMAGE_REF and review the generated changes" >&2
    exit 1
  fi
  echo "Image compliance artifacts are reproducible and match the existing generated files."
else
  echo "Updated docs/compliance/images/sbom.cdx.json and docs/compliance/images/image-licenses.json."
fi
