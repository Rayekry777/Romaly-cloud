"""Generate the non-destructive monolith-to-microservice public API inventory."""
from __future__ import annotations

from collections import Counter
import json
from pathlib import Path
from typing import Any


ROOT = Path(__file__).resolve().parents[1]
BASELINE_DIR = ROOT / "docs" / "baseline"
HTTP_METHODS = {"get", "post", "put", "patch", "delete", "head", "options"}
SERVICES = (
    "identity", "merchant", "platform", "content", "product", "trade",
    "finance", "support", "discovery",
)
ALLOWED_GATEWAY_ALIASES = {
    ("POST", "/v1/admin/refunds/export"),
    ("POST", "/v1/admin/ledger/export"),
    ("POST", "/v1/admin/ledger-entries/export"),
    ("POST", "/v1/admin/ledger_entries/export"),
    ("POST", "/v1/admin/settlements/export"),
    ("POST", "/v1/admin/settlement/export"),
    ("POST", "/v1/admin/merchant-applications/export"),
    ("POST", "/v1/admin/merchant_applications/export"),
    ("POST", "/v1/admin/applications/export"),
    ("POST", "/v1/admin/vouchers/export"),
    ("POST", "/v1/admin/voucher-products/export"),
    ("POST", "/v1/admin/voucher_products/export"),
    ("POST", "/v1/admin/orders/export"),
    ("POST", "/v1/admin/redemptions/export"),
}


def load_json(path: Path) -> Any:
    """Read one UTF-8 JSON document."""
    return json.loads(path.read_text(encoding="utf-8"))


def operation_security(document: dict[str, Any], operation: dict[str, Any]) -> list[Any]:
    """Resolve operation security using the OpenAPI root fallback."""
    return operation.get("security", document.get("security", []))


def canonical(value: Any) -> str:
    """Create a stable representation for structural comparisons."""
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


def deployed_operations() -> dict[tuple[str, str], list[dict[str, Any]]]:
    """Index every saved deployed operation without hiding multi-service aliases."""
    indexed: dict[tuple[str, str], list[dict[str, Any]]] = {}
    services = SERVICES + (("voice",) if (ROOT / "docs/openapi/voice-deployed.json").exists() else ())
    for service in services:
        path = ROOT / "docs" / "openapi" / f"{service}-deployed.json"
        document = load_json(path)
        for route, path_item in document.get("paths", {}).items():
            for method, operation in path_item.items():
                if method not in HTTP_METHODS:
                    continue
                key = (method.upper(), route)
                indexed.setdefault(key, []).append({
                    "service": service,
                    "operationId": operation.get("operationId"),
                    "responses": sorted(operation.get("responses", {})),
                    "security": operation_security(document, operation),
                    "openApiEvidence": f"docs/openapi/{service}-deployed.json",
                })
    return indexed


def deployment_evidence(service: str) -> list[str]:
    """Return checked-in deployment evidence when the service has one."""
    candidates = [f"docs/openapi/{service}-deployed.json"]
    deployment = ROOT / "docs" / "verification" / f"{service}-deployment.json"
    if deployment.exists():
        candidates.append(deployment.relative_to(ROOT).as_posix())
    return candidates


def build_inventory() -> tuple[dict[str, Any], dict[str, Any]]:
    """Build and validate the active implementation matrix and drift report."""
    baseline = load_json(BASELINE_DIR / "operations.json")
    if len(baseline) != 214:
        raise AssertionError("Frozen public baseline must contain exactly 214 operations")
    baseline_keys = {(row["method"], row["path"]) for row in baseline}
    if len(baseline_keys) != 214:
        raise AssertionError("Frozen public baseline contains duplicate method/path pairs")

    retired = {(r["method"],r["path"]) for r in load_json(BASELINE_DIR / "retired-consumer-operations.json")}
    if len(retired)!=8 or not retired.issubset(baseline_keys):
        raise AssertionError("Unexpected retired operations")
    baseline = [r for r in baseline if (r["method"], r["path"]) not in retired]
    baseline_keys = baseline_keys - retired
    extension = {(r["method"],r["path"]):r["owner"] for r in load_json(BASELINE_DIR / "storage-wechat-operations.json")}
    current = deployed_operations()
    if set(current) & retired or any(not any(item["service"]==svc for item in current.get(k, []))
                                       for k,svc in extension.items()):
        raise AssertionError("Unexpected WeChat or storage deployment")
    missing = sorted(baseline_keys - set(current))
    voice = {(row["method"],row["path"]): row["owner"]
             for row in load_json(BASELINE_DIR / "voice-operations.json")}
    if (ROOT / "docs/openapi/voice-deployed.json").exists():
        for key, owner in voice.items():
            if not any(item["service"] == owner for item in current.get(key, [])):
                raise AssertionError(f"Missing deployed voice operation {key}")
    ai = {(row["method"],row["path"]): row["owner"]
          for row in load_json(BASELINE_DIR / "ai-admin-operations.json")}
    if len(ai) != 22 or set(ai.values()) != {"platform"}:
        raise AssertionError("AI administration must be owned by platform")
    missing_ai = {k for k in ai if not any(v["service"] == "platform" for v in current.get(k, []))}
    if missing_ai:
        raise AssertionError(f"Incomplete AI administration deployment: {sorted(missing_ai)}")
    extras = sorted(set(current) - baseline_keys - set(voice) - set(ai) - set(extension))
    non_internal_extras = [key for key in extras if not key[1].startswith("/internal/")]
    if missing or non_internal_extras:
        raise AssertionError(
            f"Public deployed coverage drift: missing={missing}, nonInternalExtras={non_internal_extras}")

    routes = load_json(
        ROOT / "roamly-gateway" / "src" / "main" / "resources" / "routes" / "operations.json")
    gateway_keys = {(row["method"], row["path"]) for row in routes}
    if len(gateway_keys) != len(routes):
        raise AssertionError("Gateway route inventory contains duplicate method/path pairs")
    if retired & gateway_keys or not (baseline_keys | set(extension)).issubset(gateway_keys):
        raise AssertionError("Gateway does not cover the complete frozen public baseline")
    if not set(voice.items()).issubset({((r["method"],r["path"]),r["owner"]) for r in routes}):
        raise AssertionError("Voice gateway route ownership drift")
    if not set(ai.items()).issubset({((r["method"],r["path"]),r["owner"]) for r in routes}):
        raise AssertionError("AI gateway route ownership drift")
    aliases = gateway_keys - baseline_keys - set(voice) - set(ai) - set(extension)
    if aliases != ALLOWED_GATEWAY_ALIASES:
        raise AssertionError("Gateway aliases differ from the reviewed 14-route allowlist")

    status_policy = load_json(BASELINE_DIR / "implementation-status.json")
    overrides = status_policy.get("overrides", {})
    known_statuses = {"未确认", "未实现", "开发中", "已实现", "已废弃"}
    rows = []
    for baseline_row in baseline:
        key = (baseline_row["method"], baseline_row["path"])
        variants = sorted(current[key], key=lambda item: item["service"])
        primary = next((item for item in variants if item["service"] == baseline_row["owner"]), variants[0])
        status_key = f"{key[0]} {key[1]}"
        status_override = overrides.get(status_key, {})
        status = status_override.get("status", status_policy["defaultStatus"])
        if status not in known_statuses:
            raise AssertionError(f"Unsupported implementation status: {status}")
        baseline_responses = sorted(baseline_row.get("responses", []))
        current_responses = primary["responses"]
        baseline_security = baseline_row.get("security", [])
        security_matches = all(
            canonical(item["security"]) == canonical(baseline_security) for item in variants)
        evidence = list(status_override.get("evidence", status_policy.get("defaultEvidence", [])))
        row = {
            "method": key[0],
            "path": key[1],
            "owner": baseline_row["owner"],
            "summary": baseline_row.get("summary"),
            "implementationStatus": status,
            "statusReason": status_override.get("reason"),
            "monolithOperationId": baseline_row.get("operationId"),
            "monolithAnnotationOperationId": baseline_row.get("annotationOperationId"),
            "deployedOperationId": primary.get("operationId"),
            "deployedVariants": variants,
            "operationIdMatchesRuntime": primary.get("operationId") == baseline_row.get("operationId"),
            "operationIdMatchesAnnotation": primary.get("operationId") == baseline_row.get("annotationOperationId"),
            "securityMatches": security_matches,
            "monolithResponses": baseline_responses,
            "deployedResponses": current_responses,
            "missingResponseDeclarations": sorted(set(baseline_responses) - set(current_responses)),
            "additionalResponseDeclarations": sorted(set(current_responses) - set(baseline_responses)),
            "deploymentEvidence": deployment_evidence(primary["service"]),
            "businessEvidence": evidence,
        }
        rows.append(row)

    status_counts = Counter(row["implementationStatus"] for row in rows)
    expected_counts = dict(status_policy.get("expectedCounts", {}))
    for method,path in retired:
        prior = overrides.get(f"{method} {path}", {}).get("status", status_policy["defaultStatus"])
        expected_counts[prior] -= 1
    if dict(status_counts) != expected_counts:
        raise AssertionError(
            f"Implementation status count mismatch: actual={dict(status_counts)}, expected={expected_counts}")
    if not all(row["securityMatches"] for row in rows):
        raise AssertionError("Deployed security declarations differ from the frozen baseline")

    summary = {
        "frozenBaselineOperations": len(baseline)+len(retired),
        "retiredOperations": len(retired),
        "activeBaselineOperations": len(baseline),
        "storageWechatExtensions": len(extension),
        "deployedPublicOperationsCovered": len(baseline_keys & set(current)),
        "missingPublicOperations": len(missing),
        "extraInternalOperations": len(extras),
        "gatewayBaselineRoutes": len(baseline_keys & gateway_keys),
        "gatewayReviewedAliases": len(aliases),
        "securityMatchedOperations": sum(row["securityMatches"] for row in rows),
        "runtimeOperationIdMatched": sum(row["operationIdMatchesRuntime"] for row in rows),
        "annotationOperationIdMatched": sum(row["operationIdMatchesAnnotation"] for row in rows),
        "exactResponseDeclarations": sum(
            not row["missingResponseDeclarations"] and not row["additionalResponseDeclarations"]
            for row in rows),
        "responseDeclarationsCoverBaseline": sum(
            not row["missingResponseDeclarations"] for row in rows),
        "implementationStatusCounts": dict(status_counts),
    }
    matrix = {"summary": summary, "operations": rows}
    drift = {
        "summary": {
            "operationIdDrift": sum(not row["operationIdMatchesRuntime"] for row in rows),
            "responseDeclarationDrift": sum(
                bool(row["missingResponseDeclarations"] or row["additionalResponseDeclarations"])
                for row in rows),
            "missingResponseDeclarationOperations": sum(
                bool(row["missingResponseDeclarations"]) for row in rows),
            "extraInternalOperations": len(extras),
            "gatewayReviewedAliases": len(aliases),
        },
        "operationIdDifferences": [
            {key: row[key] for key in (
                "method", "path", "monolithOperationId",
                "monolithAnnotationOperationId", "deployedOperationId")}
            for row in rows if not row["operationIdMatchesRuntime"]
        ],
        "responseDeclarationDifferences": [
            {key: row[key] for key in (
                "method", "path", "monolithResponses", "deployedResponses",
                "missingResponseDeclarations", "additionalResponseDeclarations")}
            for row in rows
            if row["missingResponseDeclarations"] or row["additionalResponseDeclarations"]
        ],
        "extraInternalOperations": [
            {"method": method, "path": path, "services": current[(method, path)]}
            for method, path in extras
        ],
        "gatewayReviewedAliases": [
            {"method": method, "path": path} for method, path in sorted(aliases)
        ],
    }
    return matrix, drift




def write_outputs(matrix: dict[str, Any], drift: dict[str, Any]) -> None:
    """Write deterministic generated evidence files."""
    (BASELINE_DIR / "implementation-matrix.json").write_text(
        json.dumps(matrix, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (BASELINE_DIR / "contract-drift.json").write_text(
        json.dumps(drift, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def main() -> None:
    """Validate sources and refresh the current implementation evidence."""
    matrix, drift = build_inventory()
    write_outputs(matrix, drift)
    print(json.dumps(matrix["summary"], ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
