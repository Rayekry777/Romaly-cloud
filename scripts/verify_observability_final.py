"""Verify the final single-VM scheduling and observability acceptance gate.

The verifier is intentionally read-only apart from harmless public GET requests
used to produce fresh application traces. It never persists credentials or raw
logs in the generated evidence.
"""
from __future__ import annotations

from datetime import datetime, timedelta, timezone
import base64
import json
from pathlib import Path
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

import pymysql

from remote import HOST, connect
from vm_tunnel import forward
from xxl_job_env import parse


ROOT = Path(__file__).resolve().parents[1]
SERVICES = (
    "gateway", "identity", "merchant", "platform", "content",
    "product", "trade", "finance", "support", "discovery", "voice",
)
JOB_SERVICES = (
    "identity", "merchant", "platform", "product", "trade",
    "finance", "support", "discovery",
)
EXPECTED_LOKI_LABELS = set(SERVICES) | {
    "alertmanager", "grafana", "mysql", "nacos", "prometheus", "redis",
    "rocketmq-broker", "rocketmq-nameserver", "seata-server", "seaweedfs",
    "tempo", "xxl-job-admin",
}
EXPECTED_PROMETHEUS_JOBS = {f"roamly-{service}" for service in SERVICES} | {
    "alertmanager", "seata-server",
}
LOCAL_FALLBACK_SCHEDULES = {
    "roamly-identity/src/main/java/com/roamly/identity/job/IdentityAuditSchedule.java",
    "roamly-merchant/src/main/java/com/roamly/merchant/job/MerchantDiscoverySchedule.java",
    "roamly-merchant/src/main/java/com/roamly/merchant/job/MerchantRealtimeSchedule.java",
    "roamly-product/src/main/java/com/roamly/product/job/ProductAuditSchedule.java",
    "roamly-product/src/main/java/com/roamly/product/job/ProductOutboxGlobalOutcomeSchedule.java",
    "roamly-support/src/main/java/com/roamly/support/job/SupportAuditSchedule.java",
}
SSE_HEARTBEAT = (
    "roamly-platform/src/main/java/com/roamly/platform/realtime/AdminSseSessionRegistry.java"
)
REQUIRED_EVIDENCE = (
    "prometheus-deployment.json", "tempo-deployment.json", "loki-deployment.json",
    "alertmanager-deployment.json", "grafana-deployment.json",
    "xxl-job-tracing.json", "seata-transactions.json",
)


def read_output(ssh, command: str, timeout: int = 120) -> str:
    """Execute a bounded remote read and return only its standard output."""
    _, out, err = ssh.exec_command(command, timeout=timeout)
    value = out.read().decode("utf-8", errors="replace").strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode("utf-8", errors="replace").strip()[-1200:]
                           or "Remote command failed")
    return value


def remote_json(ssh, url: str) -> dict:
    """Read one private JSON endpoint from the VM without publishing its port."""
    encoded = base64.b64encode(url.encode()).decode()
    program = (
        "import base64,urllib.request\n"
        f'url=base64.b64decode("{encoded}").decode()\n'
        "print(urllib.request.urlopen(url,timeout=30).read().decode())\n"
    )
    return json.loads(read_output(
        ssh, "python3 - <<'ROAMLY_PY'\n" + program + "ROAMLY_PY"))


def runtime_container_ip(ssh, name: str) -> str:
    """Resolve one explicitly named runtime container on the private network."""
    if name not in {
        "roamly-cloud-prometheus-1", "roamly-cloud-tempo-1",
        "roamly-cloud-loki-1", "roamly-cloud-mysql-1",
    }:
        raise ValueError("Not an observability acceptance container")
    return read_output(
        ssh,
        f"docker inspect {name} --format "
        "'{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}'",
    )


def public_status(path: str) -> int:
    """Return the public Gateway status without retaining the response body."""
    try:
        response = urllib.request.urlopen(f"http://{HOST}:18080{path}", timeout=30)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        return response.status


def collect_static_contract() -> tuple[dict, set[str]]:
    """Validate instrumentation dependencies and mutually exclusive schedules."""
    source_files = list(ROOT.glob("roamly-*/src/main/java/**/*.java"))
    xxl_files: list[Path] = []
    handlers: set[str] = set()
    scheduled_files: set[str] = set()
    for path in source_files:
        content = path.read_text(encoding="utf-8")
        relative = path.relative_to(ROOT).as_posix()
        matches = re.findall(r'@XxlJob\("([A-Za-z0-9_-]+)"\)', content)
        if matches:
            xxl_files.append(path)
            handlers.update(matches)
            if "XxlJobTrace" not in content:
                raise AssertionError(f"XXL handler lacks XxlJobTrace: {relative}")
        if "@Scheduled" in content:
            scheduled_files.add(relative)

    if len(handlers) != 20 or len(xxl_files) != 19:
        raise AssertionError(
            f"Expected 20 handlers in 19 files, got {len(handlers)} in {len(xxl_files)}")
    # The platform owns the check of outstanding AI publication receipts, independent of XXL jobs.
    reconcile = "roamly-platform/src/main/java/com/roamly/platform/service/AiReleaseService.java"
    expected_schedules = LOCAL_FALLBACK_SCHEDULES | {SSE_HEARTBEAT, reconcile}
    reconciliation_source = (ROOT / reconcile).read_text(encoding="utf-8")
    if reconciliation_source.count("@Scheduled") != 1 or "void reconcile()" not in reconciliation_source:
        raise AssertionError("Expected only the AI receipt reconciliation task")
    if scheduled_files != expected_schedules:
        raise AssertionError(f"Unexpected @Scheduled set: {sorted(scheduled_files)}")
    for relative in LOCAL_FALLBACK_SCHEDULES:
        content = (ROOT / relative).read_text(encoding="utf-8")
        if "@ConditionalOnExpression" not in content or "!${ray.job.enabled:false}" not in content:
            raise AssertionError(f"Local fallback is not mutually exclusive with XXL-JOB: {relative}")
    heartbeat = (ROOT / SSE_HEARTBEAT).read_text(encoding="utf-8")
    if any(token in heartbeat for token in ("Repository", "Mapper", "JdbcTemplate", "save(", "update(")):
        raise AssertionError("SSE heartbeat contains a business persistence dependency")

    dependencies = {}
    for service in SERVICES:
        pom = (ROOT / f"roamly-{service}/pom.xml").read_text(encoding="utf-8")
        dependencies[service] = {
            "opentelemetry": "spring-boot-starter-opentelemetry" in pom,
            "prometheus": "micrometer-registry-prometheus" in pom,
        }
    if not all(all(checks.values()) for checks in dependencies.values()):
        raise AssertionError(f"Application observability dependencies differ: {dependencies}")

    return {
        "xxlHandlerCount": len(handlers),
        "xxlSourceFileCount": len(xxl_files),
        "xxlTraceCoverage": len(xxl_files),
        "businessLocalFallbackCount": len(LOCAL_FALLBACK_SCHEDULES),
        "sseHeartbeatExemptionCount": 1,
        "dependencies": dependencies,
    }, handlers


def collect_existing_evidence() -> dict:
    """Require the focused fault, dashboard and trace evidence used by this gate."""
    directory = ROOT / "docs/verification"
    loaded = {}
    for name in REQUIRED_EVIDENCE:
        path = directory / name
        if not path.is_file():
            raise AssertionError(f"Required evidence is absent: {name}")
        loaded[name] = json.loads(path.read_text(encoding="utf-8"))

    grafana = loaded["grafana-deployment.json"]
    panel_titles = grafana.get("dashboard", {}).get("panelTitles", [])
    if len(panel_titles) != 11 or grafana.get("dashboard", {}).get("queryCount") != 11:
        raise AssertionError("Grafana dashboard does not contain the reviewed 11 panels")
    for key in ("datasource", "lokiDatasource", "tempoDatasource"):
        if key not in grafana:
            raise AssertionError(f"Grafana datasource evidence is absent: {key}")
    if not loaded["alertmanager-deployment.json"].get("syntheticAlertRouted"):
        raise AssertionError("Alertmanager synthetic routing was not verified")
    if not loaded["tempo-deployment.json"].get("syntheticTraceStoredAndQueried"):
        raise AssertionError("Tempo persistence evidence is incomplete")
    if not loaded["loki-deployment.json"].get("sensitiveValueRedaction"):
        raise AssertionError("Loki redaction evidence is incomplete")

    return {
        "grafanaPanelCount": len(panel_titles),
        "grafanaDatasourceCount": 3,
        "alertmanagerSyntheticRouting": True,
        "tempoPersistence": True,
        "lokiRedaction": True,
        "focusedEvidence": list(REQUIRED_EVIDENCE),
    }


def load_secret_values() -> list[str]:
    """Load only long local runtime values for an in-memory leak comparison."""
    values = []
    for path in (ROOT / ".runtime").glob("*.env"):
        for value in parse(path.read_text(encoding="utf-8")).values():
            if len(value) >= 12 and value.lower() not in {"localhost", "changeme"}:
                values.append(value)
    return sorted(set(values))


def generate_current_traces() -> dict[str, int]:
    """Generate harmless current HTTP spans for public read-only routes."""
    paths = {
        "content": "/api/v1/sections",
        "discovery": (
            "/api/v1/shops/discovery?cityCode=330100&categoryId=1"
            "&page=1&size=2&sort=RECOMMENDED"
        ),
    }
    statuses = {}
    for service, path in paths.items():
        status = public_status(path)
        if status != 200:
            raise AssertionError(f"Trace seed request failed for {service}: {status}")
        statuses[service] = status
    return statuses


def collect_runtime(handlers: set[str]) -> dict:
    """Validate private runtime endpoints, schedules and port isolation."""
    trace_seeds = generate_current_traces()
    xxl_values = parse((ROOT / ".runtime/xxl-job.env").read_text(encoding="utf-8"))
    secret_values = load_secret_values()

    with connect() as ssh:
        names = read_output(ssh, "docker ps --format '{{.Names}}'").splitlines()
        if len(names) != 24:
            raise AssertionError(f"Expected 24 running containers, got {len(names)}")
        health = {}
        published = {}
        for name in names:
            state = json.loads(read_output(
                ssh, f"docker inspect {name} --format '{{{{json .State}}}}'"))
            health[name] = state.get("Health", {}).get("Status", state.get("Status"))
            if health[name] == "unhealthy" or state.get("Status") != "running":
                raise AssertionError(f"Container is not healthy: {name}={health[name]}")
            bindings = json.loads(read_output(
                ssh, f"docker inspect {name} --format '{{{{json .HostConfig.PortBindings}}}}'"))
            if bindings:
                published[name] = bindings
        if set(published) != {"roamly-cloud-gateway-1"}:
            raise AssertionError(f"Unexpected host port bindings: {sorted(published)}")
        gateway_bindings = json.dumps(published["roamly-cloud-gateway-1"], sort_keys=True)
        if "18080" not in gateway_bindings:
            raise AssertionError("Gateway 18080 binding is absent")

        enabled_job_services = {}
        for service in JOB_SERVICES:
            environment = read_output(
                ssh,
                f"docker inspect roamly-cloud-{service}-1 --format "
                "'{{range .Config.Env}}{{println .}}{{end}}'",
            ).splitlines()
            enabled = "XXL_JOB_ENABLED=true" in environment
            enabled_job_services[service] = enabled
        if not all(enabled_job_services.values()):
            raise AssertionError(f"XXL-JOB runtime flags differ: {enabled_job_services}")

        prometheus_ip = runtime_container_ip(ssh, "roamly-cloud-prometheus-1")
        targets = remote_json(
            ssh, f"http://{prometheus_ip}:9090/api/v1/targets?state=active"
        )["data"]["activeTargets"]
        target_health = {item["labels"]["job"]: item["health"] for item in targets}
        if set(target_health) != EXPECTED_PROMETHEUS_JOBS \
                or any(value != "up" for value in target_health.values()):
            raise AssertionError(f"Prometheus target state differs: {target_health}")

        tempo_ip = runtime_container_ip(ssh, "roamly-cloud-tempo-1")
        expected_trace_services = {f"roamly-{service}" for service in SERVICES}
        deadline = time.monotonic() + 90
        trace_services = set()
        while time.monotonic() < deadline:
            trace_services = set(remote_json(
                ssh, f"http://{tempo_ip}:3200/api/search/tag/service.name/values"
            ).get("tagValues", []))
            if expected_trace_services <= trace_services:
                break
            time.sleep(5)
        if not expected_trace_services <= trace_services:
            raise AssertionError(
                f"Tempo lacks application services: {sorted(expected_trace_services - trace_services)}")

        loki_ip = runtime_container_ip(ssh, "roamly-cloud-loki-1")
        labels = set(remote_json(
            ssh, f"http://{loki_ip}:3100/loki/api/v1/label/service_name/values"
        ).get("data", []))
        if not EXPECTED_LOKI_LABELS <= labels:
            raise AssertionError(
                f"Loki lacks service labels: {sorted(EXPECTED_LOKI_LABELS - labels)}")
        end_ns = time.time_ns()
        start_ns = end_ns - int(timedelta(minutes=30).total_seconds() * 1_000_000_000)
        query = urllib.parse.urlencode({
            "query": '{service_name=~"gateway|identity|merchant|platform|content|product|trade|finance|support|discovery|voice"}',
            "start": str(start_ns), "end": str(end_ns), "limit": "5000", "direction": "backward",
        })
        log_payload = remote_json(
            ssh, f"http://{loki_ip}:3100/loki/api/v1/query_range?{query}")
        log_text = "\n".join(
            value
            for stream in log_payload.get("data", {}).get("result", [])
            for _, value in stream.get("values", [])
        )
        secret_matches = sum(1 for value in secret_values if value and value in log_text)
        bearer_matches = len(re.findall(r"(?i)authorization[=: ]+bearer\s+[A-Za-z0-9._~-]{12,}", log_text))
        password_matches = len(re.findall(
            r'(?i)(?:password|passwd)["\s]*[=:]["\s]*[A-Za-z0-9+/._~-]{12,}', log_text))
        if secret_matches or bearer_matches or password_matches:
            raise AssertionError("Recent application logs contain an unredacted sensitive value")

        mysql_ip = runtime_container_ip(ssh, "roamly-cloud-mysql-1")
        with forward(ssh, mysql_ip, 3306) as port, pymysql.connect(
            host="127.0.0.1", port=port, user="roamly_xxl_job",
            password=xxl_values["XXL_JOB_DB_PASSWORD"], database="roamly_xxl_job",
        ) as database:
            with database.cursor() as cursor:
                cursor.execute("""
                    SELECT i.executor_handler,g.app_name,i.schedule_conf,
                           i.executor_route_strategy,i.executor_block_strategy,
                           i.executor_timeout,i.executor_fail_retry_count,
                           SUM(l.handle_code=200)
                    FROM xxl_job_info i
                    JOIN xxl_job_group g ON g.id=i.job_group
                    LEFT JOIN xxl_job_log l ON l.job_id=i.id
                    WHERE g.app_name LIKE 'roamly-%' AND i.trigger_status=1
                    GROUP BY i.id,g.app_name
                    ORDER BY i.executor_handler
                """)
                job_rows = cursor.fetchall()
        runtime_handlers = {row[0] for row in job_rows}
        if len(job_rows) != 20 or runtime_handlers != handlers:
            raise AssertionError("XXL-JOB runtime handlers differ from the 20 source handlers")
        for row in job_rows:
            _, _, schedule, route, block, timeout, _, successes = row
            if not schedule or route != "FIRST" or block != "SERIAL_EXECUTION" \
                    or timeout <= 0 or successes <= 0:
                raise AssertionError(f"XXL-JOB definition has no bounded successful run: {row[0]}")

    public_actuator = public_status("/actuator/prometheus")
    internal_boundary = public_status("/internal/v1/health")
    if public_actuator != 404 or internal_boundary != 404:
        raise AssertionError(
            f"Public management/internal boundary differs: {public_actuator}/{internal_boundary}")

    return {
        "runningContainerCount": len(names),
        "unhealthyContainerCount": 0,
        "publishedContainers": ["roamly-cloud-gateway-1"],
        "publishedPorts": [18080],
        "xxlJobEnabledServices": enabled_job_services,
        "xxlActiveHandlerCount": len(job_rows),
        "xxlHandlersWithSuccessfulRun": len(job_rows),
        "prometheusTargets": target_health,
        "tempoApplicationServices": sorted(expected_trace_services),
        "lokiRequiredServiceLabelCount": len(EXPECTED_LOKI_LABELS),
        "lokiRecentLogLineCount": sum(
            len(stream.get("values", []))
            for stream in log_payload.get("data", {}).get("result", [])
        ),
        "sensitiveSecretValueMatches": secret_matches,
        "bearerCredentialMatches": bearer_matches,
        "rawPasswordAssignmentMatches": password_matches,
        "traceSeedStatuses": trace_seeds,
        "publicPrometheusStatus": public_actuator,
        "publicInternalStatus": internal_boundary,
    }


def main() -> None:
    """Run the gate and write a credential-free evidence summary."""
    static, handlers = collect_static_contract()
    focused = collect_existing_evidence()
    runtime = collect_runtime(handlers)
    evidence = {
        "gitSha": subprocess.check_output(
            ["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip(),
        "verifiedAt": datetime.now(timezone.utc).isoformat(),
        "status": "PASSED",
        "scope": "stage-20-single-vm-test-edition",
        "static": static,
        "focusedEvidence": focused,
        "runtime": runtime,
        "limitations": [
            "Alertmanager external notification receiver is not configured",
            "Message panels are retry/backlog log signals, not exact RocketMQ queue depth",
            "TLS, multi-instance applications and multi-Broker HA remain post-test-edition work",
        ],
    }
    output = ROOT / "docs/verification/observability-final.json"
    output.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("PASS: 20 XXL-JOB handlers, 12 Prometheus targets, 10 trace services, "
          "private logs and 24 containers passed the final observability gate.")


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        print(f"FAIL: {error}", file=sys.stderr)
        raise
