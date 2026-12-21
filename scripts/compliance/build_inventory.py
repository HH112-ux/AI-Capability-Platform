#!/usr/bin/env python3
"""Normalize a CycloneDX Maven SBOM and build deterministic compliance artifacts."""

from __future__ import annotations

import argparse
import json
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any


CYCLONEDX_PLUGIN_VERSION = "2.9.3"
DEPENDENCY_PLUGIN_VERSION = "3.11.0"
SCOPE_ORDER = {"compile": 0, "runtime": 1, "test": 2}

SPDX_URLS = {
    "Apache-2.0": "https://www.apache.org/licenses/LICENSE-2.0",
    "BSD-2-Clause": "https://spdx.org/licenses/BSD-2-Clause.html",
    "BSD-3-Clause": "https://spdx.org/licenses/BSD-3-Clause.html",
    "CC0-1.0": "https://creativecommons.org/publicdomain/zero/1.0/",
    "EPL-2.0": "https://www.eclipse.org/legal/epl-2.0/",
    "GPL-2.0-with-classpath-exception": "https://www.gnu.org/software/classpath/license.html",
    "LGPL-2.1-only": "https://www.gnu.org/licenses/old-licenses/lgpl-2.1-standalone.html",
    "LGPL-2.1-or-later": "https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html",
    "MIT": "https://opensource.org/license/mit/",
    "MIT-0": "https://spdx.org/licenses/MIT-0.html",
}

PERMISSIVE_LICENSES = {
    "Apache-2.0",
    "BSD-2-Clause",
    "BSD-3-Clause",
    "CC0-1.0",
    "MIT",
    "MIT-0",
}

# Three legacy POM values do not carry an accurate SPDX identifier. Each override
# is backed by the upstream license page and, for ANTLR, the 4.3.4/3.5.3 sources.
NORMALIZATIONS: dict[str, dict[str, Any]] = {
    "org.antlr:antlr-runtime:3.5.3": {
        "expectedRaw": [
            {"name": "BSD licence", "url": "http://antlr.org/license.html"}
        ],
        "normalized": [{"id": "BSD-3-Clause"}],
        "evidence": (
            "Maven POM 仅声明 'BSD licence'；antlr-runtime 3.5.3 源码文件头包含三条款 BSD 文本，"
            "https://www.antlr.org/license.html 亦声明三条款 BSD 许可证。"
        ),
    },
    "org.antlr:ST4:4.3.4": {
        "expectedRaw": [{"id": "BSD-4-Clause"}],
        "normalized": [{"id": "BSD-3-Clause"}],
        "evidence": (
            "CycloneDX 将旧 POM URL 映射为 BSD-4-Clause，但 ST4 4.3.4 源码文件头包含三条款 BSD 文本，"
            "且 POM URL http://www.antlr.org/license.html 指向三条款 BSD 许可证。"
        ),
    },
    "com.tngtech.archunit:archunit:1.5.1": {
        "expectedRaw": [{"id": "Apache-2.0"}, {"id": "BSD-4-Clause"}],
        "normalized": [{"id": "Apache-2.0"}, {"id": "BSD-3-Clause"}],
        "evidence": (
            "ArchUnit POM 声明 Apache-2.0 及指向 ASM 的 BSD 许可证；"
            "https://asm.ow2.io/license.html 明确为三条款 BSD 许可证。"
        ),
    },
}

# Manual binary-level audit for artifacts that publish embedded third-party
# metadata. The validation script requires each host coordinate to remain present.
EMBEDDED_AUDIT: list[dict[str, Any]] = [
    {
        "hostComponent": "org.postgresql:postgresql:42.7.15",
        "status": "reviewed",
        "findings": [
            {
                "component": "com.ongres.scram:scram-client:3.2",
                "license": "BSD-2-Clause",
                "evidence": "META-INF/licenses/com.ongres.scram/scram-client-3.2/META-INF/LICENSE",
            },
            {
                "component": "com.ongres.scram:scram-common:3.2",
                "license": "BSD-2-Clause",
                "evidence": "META-INF/licenses/com.ongres.scram/scram-common-3.2/META-INF/LICENSE",
            },
            {
                "component": "com.ongres.stringprep:saslprep:2.2",
                "license": "BSD-2-Clause",
                "evidence": "META-INF/licenses/com.ongres.stringprep/saslprep-2.2/META-INF/LICENSE",
            },
            {
                "component": "com.ongres.stringprep:stringprep:2.2",
                "license": "BSD-2-Clause",
                "evidence": "META-INF/licenses/com.ongres.stringprep/stringprep-2.2/META-INF/LICENSE",
            },
        ],
    },
    {
        "hostComponent": "com.github.docker-java:docker-java-transport-zerodep:3.7.1",
        "status": "reviewed",
        "findings": [
            {
                "component": "org.apache.httpcomponents.client5:httpclient5:5.5.1",
                "license": "Apache-2.0",
                "evidence": "内嵌 META-INF/maven 坐标、重定位类包及 META-INF/NOTICE",
            },
            {
                "component": "org.apache.httpcomponents.core5:httpcore5:5.3.6",
                "license": "Apache-2.0",
                "evidence": "内嵌 META-INF/maven 坐标、重定位类包及 META-INF/NOTICE",
            },
            {
                "component": "org.apache.httpcomponents.core5:httpcore5-h2:5.3.6",
                "license": "Apache-2.0",
                "evidence": "内嵌 META-INF/maven 坐标、重定位类包及 META-INF/NOTICE",
            },
        ],
    },
    {
        "hostComponent": "org.testcontainers:testcontainers:2.0.5",
        "status": "needs-review",
        "findings": [
            {
                "component": "shaded FastDoubleParser classes",
                "license": "嵌入声明相互冲突",
                "evidence": (
                    "META-INF/FastDoubleParser-LICENSE 为 Apache-2.0；"
                    "META-INF/FastDoubleParser-NOTICE 称采用 MIT 并提及 BSL 派生部分；"
                    "META-INF/thirdparty-LICENSE 含 MIT 与 BSD-2-Clause 文本。"
                ),
            },
            {
                "component": "shaded BouncyCastle classes",
                "license": "未见可读纯文本许可证文件",
                "evidence": (
                    "jar 中存在 org/testcontainers/shaded/org/bouncycastle/** 类，"
                    "但未发现可读的 BouncyCastle 纯文本许可证资源。"
                ),
            },
        ],
    },
]


def fail(message: str) -> None:
    raise SystemExit(f"compliance generation failed: {message}")


def coordinate(group: str, name: str, version: str) -> str:
    return f"{group}:{name}:{version}"


def component_coordinate(component: dict[str, Any]) -> str:
    return coordinate(component["group"], component["name"], component["version"])


def raw_license_identity(entry: dict[str, Any]) -> dict[str, str]:
    if "expression" in entry:
        return {"expression": entry["expression"]}
    license_obj = entry.get("license")
    if not isinstance(license_obj, dict):
        fail(f"unsupported license entry: {entry!r}")
    result: dict[str, str] = {}
    for key in ("id", "name", "url"):
        value = license_obj.get(key)
        if value:
            result[key] = value
    if not result.get("id") and not result.get("name") and not result.get("expression"):
        fail(f"license entry has no identity: {entry!r}")
    return result


def license_sort_key(entry: dict[str, str]) -> tuple[str, str]:
    return entry.get("id", entry.get("expression", entry.get("name", ""))), entry.get("url", "")


def normalize_licenses(
    component: dict[str, Any], coord: str
) -> tuple[list[dict[str, str]], list[dict[str, str]], bool]:
    raw = [raw_license_identity(entry) for entry in component.get("licenses", [])]
    if not raw:
        fail(f"{coord} has no declared license metadata")

    override = NORMALIZATIONS.get(coord)
    if override:
        if raw != override["expectedRaw"]:
            fail(
                f"{coord} raw license metadata changed: expected {override['expectedRaw']!r}, got {raw!r}"
            )
        normalized = []
        for item in override["normalized"]:
            license_id = item["id"]
            url = item.get("url") or SPDX_URLS.get(license_id)
            if not url:
                fail(f"no canonical license URL for {license_id}")
            normalized.append({"id": license_id, "url": url})
        return raw, sorted(normalized, key=license_sort_key), True

    normalized = []
    for item in raw:
        if "expression" in item:
            fail(f"{coord} uses an SPDX expression not handled by this generator: {item!r}")
        license_id = item.get("id")
        if not license_id:
            fail(f"{coord} has an unnormalized or unknown license declaration: {item!r}")
        url = item.get("url") or SPDX_URLS.get(license_id)
        if not url:
            fail(f"{coord} uses {license_id} without a known canonical URL")
        normalized.append({"id": license_id, "url": url})
    return raw, sorted(normalized, key=license_sort_key), False


def collect_maven_tree(root: dict[str, Any]) -> dict[tuple[str, str, str], dict[str, Any]]:
    records: dict[tuple[str, str, str], dict[str, Any]] = defaultdict(
        lambda: {"scopes": set(), "direct": False}
    )

    def visit(node: dict[str, Any], is_direct: bool) -> None:
        if node.get("classifier"):
            fail(f"classifier is not supported by this inventory: {node!r}")
        if node.get("type") not in ("jar", ""):
            fail(f"non-jar Maven type is not supported: {node!r}")
        key = (node["groupId"], node["artifactId"], node["version"])
        scope = node.get("scope")
        if scope not in SCOPE_ORDER:
            fail(f"{node['groupId']}:{node['artifactId']} has unsupported scope {scope!r}")
        records[key]["scopes"].add(scope)
        records[key]["direct"] = records[key]["direct"] or is_direct
        for child in node.get("children", []):
            visit(child, False)

    for direct_child in root.get("children", []):
        visit(direct_child, True)
    return records


def build_review_items(components: list[dict[str, Any]]) -> list[dict[str, Any]]:
    items = []
    for component in components:
        license_ids = sorted({entry["id"] for entry in component["licenses"]})
        has_multiple = len(license_ids) > 1
        has_non_permissive = any(item not in PERMISSIVE_LICENSES for item in license_ids)
        if not has_multiple and not has_non_permissive:
            continue

        categories = []
        notes = []
        if has_multiple:
            categories.append("multiple-licenses")
            notes.append(
                "Maven POM 声明多个许可证；未核对上游适用关系前，不推定是任选其一还是分别适用于不同代码部分。"
            )
        if has_non_permissive:
            categories.append("copyleft-or-conditional")
            notes.append(
                "分发或重组前需核对所选许可证、版权与来源提供义务及链接或分发方式。"
            )
        if component["maven"]["scopes"] == ["test"]:
            notes.append("仅 test 作用域；需确认最终运行制品不包含该依赖。")

        items.append(
            {
                "component": component["coordinate"],
                "maven": component["maven"],
                "licenses": license_ids,
                "categories": sorted(categories),
                "review": "".join(notes),
            }
        )
    return sorted(items, key=lambda item: item["component"])


def markdown_license_links(licenses: list[dict[str, str]]) -> str:
    return "、".join(f"[`{item['id']}`]({item['url']})" for item in licenses)


def pom_url(component: dict[str, Any]) -> str:
    group_path = component["group"].replace(".", "/")
    artifact = component["artifact"]
    version = component["version"]
    return (
        f"https://repo.maven.apache.org/maven2/{group_path}/{artifact}/{version}/"
        f"{artifact}-{version}.pom"
    )


def render_notices(
    inventory: dict[str, Any], sbom_timestamp: str
) -> str:
    components = inventory["components"]
    summary = inventory["summary"]
    by_coordinate = {component["coordinate"]: component for component in components}
    lines = [
        "# 第三方开源组件声明",
        "",
        "> 本文件由 `scripts/generate-compliance.sh` 自动生成，请勿手工修改。",
        "> 更新 Maven 依赖后应重新生成并审阅差异；工程清单不构成法律意见。",
        "",
        f"- 依赖快照时间（UTC）：`{sbom_timestamp}`",
        f"- 项目：`{inventory['project']['groupId']}:{inventory['project']['artifactId']}:{inventory['project']['version']}`",
        f"- 覆盖范围：{summary['totalComponents']} 个第三方 Maven 组件，其中直接依赖 "
        f"{summary['directComponents']} 个、传递依赖 {summary['transitiveComponents']} 个。",
        f"- Maven 作用域：compile {summary['scopeCounts']['compile']} 个、"
        f"runtime {summary['scopeCounts']['runtime']} 个、test {summary['scopeCounts']['test']} 个。",
        "- 本项目自身采用 [MIT 许可证](LICENSE)，版权署名为 Caspian；第三方组件适用各自许可证。",
        "",
        "## 范围说明",
        "",
        "- 许可证来自 Maven 解析出的实际版本、组件 POM 元数据和 CycloneDX 插件结果；本表保留多许可证声明，不擅自替上游选择许可。",
        "- CycloneDX 组件中的 `scope: required` 表示依赖不是可选的；Maven 的实际 `compile`、`runtime`、`test` 作用域记录在组件属性 `platform.maven.scopes` 和本清单中。",
        "- 不包含本项目自身、Maven 构建插件、Docker 镜像及其操作系统包、PostgreSQL 扩展、外部模型/IdP 服务，也不覆盖所有已重打包 jar 的逐类扫描。",
        "- 对已发布内嵌许可元数据的 jar 做了人工补充复核，见“嵌入组件人工复核”；机器可读结果同时写入 `docs/compliance/dependency-licenses.json`。",
        "",
        "## 许可证分布",
        "",
        "同一组件声明多个许可证时会在每个许可证下各计一次，因此合计可能大于组件总数。",
        "",
        "| SPDX 标识 | 组件数 | 许可证参考 |",
        "|---|---:|---|",
    ]
    for license_id, count in sorted(inventory["summary"]["licenseCounts"].items()):
        url = SPDX_URLS.get(license_id)
        if not url:
            fail(f"no documentation URL for license {license_id}")
        lines.append(f"| `{license_id}` | {count} | [许可证文本或说明]({url}) |")

    lines.extend(
        [
            "",
            "## 需复核的非宽松或多许可证项",
            "",
            "| Maven 坐标 | Maven 作用域 | 直接依赖 | 声明许可证 | 复核提示 |",
            "|---|---|---|---|---|",
        ]
    )
    for item in inventory["reviewItems"]:
        scopes = ", ".join(f"`{scope}`" for scope in item["maven"]["scopes"])
        direct = "是" if item["maven"]["direct"] else "否"
        licenses = "、".join(f"[`{license}`]({SPDX_URLS[license]})" for license in item["licenses"])
        lines.append(
            f"| `{item['component']}` | {scopes} | {direct} | {licenses} | {item['review']} |"
        )

    lines.extend(
        [
            "",
            "## SPDX 标识校正",
            "",
            "以下旧 POM 元数据没有准确的 SPDX 标识。生成器仅在记录依据后校正，原始值与依据保留在机器可读清单中。",
            "",
            "| Maven 坐标 | 原始插件结果 | 校正结果 | 依据 |",
            "|---|---|---|---|",
        ]
    )
    for item in inventory["licenseNormalizations"]:
        raw = ", ".join(
            f"`{entry.get('id') or entry.get('name')}`" for entry in item["rawLicenses"]
        )
        normalized = ", ".join(f"`{entry['id']}`" for entry in item["normalizedLicenses"])
        lines.append(f"| `{item['component']}` | {raw} | {normalized} | {item['evidence']} |")

    lines.extend(
        [
            "",
            "## 嵌入组件人工复核",
            "",
            "这些代码随宿主 jar 重打包，不出现在 Maven 依赖树中。复核针对当前快照；升级宿主组件后必须重新检查 jar 内的许可文件。",
            "",
        ]
    )
    status_labels = {
        "reviewed": "已核对",
        "needs-review": "存在冲突或缺失，需在分发前复核",
    }
    for audit in inventory["embeddedAudit"]:
        host = audit["hostComponent"]
        host_component = by_coordinate[host]
        scopes = ", ".join(f"`{scope}`" for scope in host_component["maven"]["scopes"])
        lines.append(
            f"### `{host}`（Maven 作用域：{scopes}；{status_labels[audit['status']]}）"
        )
        lines.append("")
        for finding in audit["findings"]:
            lines.append(
                f"- `{finding['component']}`：{finding['license']}。证据：`{finding['evidence']}`"
            )
        lines.append("")

    lines.extend(
        [
            "## Maven 组件清单",
            "",
            "| Maven 坐标 | Maven 作用域 | 直接依赖 | 声明许可证 | 上游 POM |",
            "|---|---|---|---|---|",
        ]
    )
    for component in components:
        scopes = ", ".join(f"`{scope}`" for scope in component["maven"]["scopes"])
        direct = "是" if component["maven"]["direct"] else "否"
        licenses = markdown_license_links(component["licenses"])
        lines.append(
            f"| `{component['coordinate']}` | {scopes} | {direct} | {licenses} | "
            f"[POM]({pom_url(component)}) |"
        )

    lines.extend(
        [
            "",
            "## 使用边界",
            "",
            "- 本清单记录依赖版本和上游声明的工程证据，不替代对具体分发方式的法律评估。",
            "- 构建或发布制品时应保留上游 `LICENSE`、`NOTICE` 及其他随包许可文本；若修改或重打包第三方代码，需重新评审对应义务。",
            "- 发现缺失、冲突或新版本变化时，在合并或发布前更新本清单和 `docs/compliance/README.md`，不要把未解决项静默删除。",
            "",
        ]
    )
    return "\n".join(lines)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--raw-sbom", type=Path, required=True)
    parser.add_argument("--dependency-tree", type=Path, required=True)
    parser.add_argument("--timestamp", required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--notices", type=Path, required=True)
    args = parser.parse_args()

    sbom = json.loads(args.raw_sbom.read_text(encoding="utf-8"))
    tree = json.loads(args.dependency_tree.read_text(encoding="utf-8"))
    if sbom.get("bomFormat") != "CycloneDX":
        fail("input is not a CycloneDX BOM")
    if sbom.get("specVersion") != "1.6":
        fail(f"unexpected CycloneDX version: {sbom.get('specVersion')}")
    if sbom.get("serialNumber"):
        fail("serialNumber must be disabled for deterministic output")

    metadata = sbom.get("metadata", {})
    metadata["timestamp"] = args.timestamp
    root_component = metadata.get("component", {})
    root_licenses = [
        raw_license_identity(entry) for entry in root_component.get("licenses", [])
    ]
    if [entry.get("id") for entry in root_licenses] != ["MIT"]:
        fail(f"root POM license must resolve to MIT, got {root_licenses!r}")

    maven_records = collect_maven_tree(tree)
    raw_components = sbom.get("components", [])
    if not raw_components:
        fail("SBOM has no components")

    component_map: dict[tuple[str, str, str], dict[str, Any]] = {}
    inventory_components: list[dict[str, Any]] = []
    normalization_records: list[dict[str, Any]] = []
    for component in raw_components:
        key = (component["group"], component["name"], component["version"])
        if key in component_map:
            fail(f"duplicate SBOM component: {key}")
        component_map[key] = component

    tree_keys = set(maven_records)
    sbom_keys = set(component_map)
    if tree_keys != sbom_keys:
        missing = sorted(tree_keys - sbom_keys)
        extra = sorted(sbom_keys - tree_keys)
        fail(f"Maven tree and SBOM coverage differ; missing={missing}, extra={extra}")

    for key in sorted(component_map):
        component = component_map[key]
        coord = component_coordinate(component)
        record = maven_records[key]
        scopes = sorted(record["scopes"], key=lambda item: SCOPE_ORDER[item])
        raw_licenses, normalized_licenses, was_normalized = normalize_licenses(component, coord)

        component["licenses"] = [
            {"license": {"id": item["id"], "url": item["url"]}}
            for item in normalized_licenses
        ]
        properties = [
            item
            for item in component.get("properties", [])
            if item.get("name") not in {"platform.maven.scopes", "platform.maven.direct"}
        ]
        properties.extend(
            [
                {"name": "platform.maven.direct", "value": "true" if record["direct"] else "false"},
                {"name": "platform.maven.scopes", "value": ",".join(scopes)},
            ]
        )
        if was_normalized:
            properties.append(
                {
                    "name": "platform.license.normalized",
                    "value": "reviewed; see docs/compliance/dependency-licenses.json",
                }
            )
        component["properties"] = sorted(
            properties, key=lambda item: (item["name"], item["value"])
        )

        if was_normalized:
            override = NORMALIZATIONS[coord]
            normalization_records.append(
                {
                    "component": coord,
                    "rawLicenses": raw_licenses,
                    "normalizedLicenses": normalized_licenses,
                    "evidence": override["evidence"],
                }
            )

        external_references = sorted(
            component.get("externalReferences", []),
            key=lambda item: (item.get("type", ""), item.get("url", "")),
        )
        inventory_components.append(
            {
                "coordinate": coord,
                "group": component["group"],
                "artifact": component["name"],
                "version": component["version"],
                "purl": component["purl"],
                "maven": {"direct": record["direct"], "scopes": scopes},
                "licenses": normalized_licenses,
                "externalReferences": external_references,
            }
        )

    sbom["components"] = sorted(
        component_map.values(),
        key=lambda item: (item["group"], item["name"], item["version"], item.get("purl", "")),
    )
    if sbom.get("dependencies"):
        for dependency in sbom["dependencies"]:
            dependency["dependsOn"] = sorted(set(dependency.get("dependsOn", [])))
        sbom["dependencies"] = sorted(sbom["dependencies"], key=lambda item: item["ref"])

    inventory_components.sort(key=lambda item: item["coordinate"])
    direct_components = [item for item in inventory_components if item["maven"]["direct"]]
    scope_counts = Counter(
        scope for item in inventory_components for scope in item["maven"]["scopes"]
    )
    license_counts = Counter(
        license_entry["id"]
        for item in inventory_components
        for license_entry in item["licenses"]
    )
    by_coordinate = {item["coordinate"]: item for item in inventory_components}
    for audit in EMBEDDED_AUDIT:
        if audit["hostComponent"] not in by_coordinate:
            fail(
                f"embedded audit refers to missing component {audit['hostComponent']}; "
                "re-audit the new artifact version"
            )

    expected_normalizations = set(NORMALIZATIONS)
    if {item["component"] for item in normalization_records} != expected_normalizations:
        fail("not all expected license normalizations were applied")

    inventory = {
        "schemaVersion": 1,
        "project": {
            "groupId": root_component["group"],
            "artifactId": root_component["name"],
            "version": root_component["version"],
            "purl": root_component["purl"],
            "license": "MIT",
        },
        "snapshotTimestamp": args.timestamp,
        "generator": {
            "sbom": f"org.cyclonedx:cyclonedx-maven-plugin:{CYCLONEDX_PLUGIN_VERSION}",
            "dependencyTree": (
                f"org.apache.maven.plugins:maven-dependency-plugin:{DEPENDENCY_PLUGIN_VERSION}"
            ),
            "sbomSchemaVersion": "1.6",
            "serialNumberIncluded": False,
        },
        "scope": {
            "includedMavenScopes": ["compile", "runtime", "test"],
            "excluded": [
                "project itself",
                "Maven build plugins",
                "Docker images and operating-system packages",
                "database extensions and external model or IdP services",
                "unreviewed bytecode shaded into dependency jars",
            ],
        },
        "summary": {
            "totalComponents": len(inventory_components),
            "directComponents": len(direct_components),
            "transitiveComponents": len(inventory_components) - len(direct_components),
            "scopeCounts": {
                scope: scope_counts[scope] for scope in ("compile", "runtime", "test")
            },
            "licenseCounts": dict(sorted(license_counts.items())),
        },
        "licenseNormalizations": sorted(
            normalization_records, key=lambda item: item["component"]
        ),
        "reviewItems": build_review_items(inventory_components),
        "embeddedAudit": EMBEDDED_AUDIT,
        "components": inventory_components,
    }

    args.output_dir.mkdir(parents=True, exist_ok=True)
    args.notices.parent.mkdir(parents=True, exist_ok=True)
    (args.output_dir / "sbom.cdx.json").write_text(
        json.dumps(sbom, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    (args.output_dir / "dependency-licenses.json").write_text(
        json.dumps(inventory, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    args.notices.write_text(render_notices(inventory, args.timestamp), encoding="utf-8")

    print(
        f"Generated compliance artifacts for {len(inventory_components)} components "
        f"({len(direct_components)} direct, {len(inventory_components) - len(direct_components)} transitive)."
    )


if __name__ == "__main__":
    main()
