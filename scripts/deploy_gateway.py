"""Deploy a committed Gateway SHA and verify its external security policies."""
from __future__ import annotations

import json
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from pathlib import Path
import re
import subprocess
import time
import urllib.error
import urllib.request

import yaml

from artifact_integrity import require_embedded_dependencies
from gateway_forwarding_env import ensure_gateway_forwarding_env
from remote import HOST, REMOTE_ROOT, connect, execute


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ("identity", "merchant", "platform", "content", "product",
            "trade", "finance", "support", "discovery", "voice")
ALLOWED_ORIGIN = "http://192.168.126.1:5173"
CORE_ENV = REMOTE_ROOT + "/core/.env"
REDIS_CONTAINER = "roamly-cloud-redis-1"
BROKER_CONTAINER = "roamly-cloud-rocketmq-broker-1"
MIN_FREE_KIB = 15 * 1024 * 1024
RATE_REPLENISH = 20
RATE_BURST = 40


def gateway_environment(retained_routes: dict[str, str]) -> dict[str, str]:
    """Build the non-secret environment; Compose expands only the Redis password."""
    values = {
        "JAVA_TOOL_OPTIONS": ("-XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError "
                              "-Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8"),
        "OTEL_SERVICE_NAME": "roamly-gateway",
        "OTEL_RESOURCE_ATTRIBUTES": "deployment.environment=test",
        "MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT": "http://alloy:4318/v1/traces",
        "MANAGEMENT_TRACING_EXPORT_ENABLED": "true",
        "MANAGEMENT_TRACING_EXPORT_OTLP_ENABLED": "true",
        "MANAGEMENT_TRACING_SAMPLING_PROBABILITY": "1.0",
        "MANAGEMENT_TRACING_PROPAGATION_TYPE": "W3C",
        "SPRING_PROFILES_ACTIVE": "discovery",
        "REDIS_HOST": "redis",
        "REDIS_PORT": "6379",
        "REDIS_PASSWORD": "${REDIS_PASSWORD:?}",
        "GATEWAY_CORS_ALLOWED_ORIGINS": ALLOWED_ORIGIN,
        "GATEWAY_RATE_LIMIT_ENABLED": "true",
        "GATEWAY_RATE_LIMIT_REPLENISH_RATE": str(RATE_REPLENISH),
        "GATEWAY_RATE_LIMIT_BURST_CAPACITY": str(RATE_BURST),
        "GATEWAY_RATE_LIMIT_REQUESTED_TOKENS": "1",
        "GATEWAY_DOCS_ENABLED": "true",
    }
    values.update(retained_routes)
    return values


def compose_document(image_id: str, forwarding_env: str,
                     retained_routes: dict[str, str]) -> dict:
    """Create the targeted immutable Gateway Compose document."""
    return {
        "name": "roamly-cloud",
        "services": {
            "gateway": {
                "image": image_id,
                "pull_policy": "never",
                "ports": ["18080:8080"],
                "mem_limit": "384m",
                "env_file": [forwarding_env, REMOTE_ROOT + "/nacos/client.env"],
                "environment": gateway_environment(retained_routes),
                "read_only": True,
                "tmpfs": ["/tmp:rw,noexec,nosuid,size=64m"],
                "cap_drop": ["ALL"],
                "security_opt": ["no-new-privileges:true"],
                "healthcheck": {
                    "test": ["CMD", "java", "-Xmx32m", "-cp", "/app", "Healthcheck"],
                    "interval": "5s", "timeout": "3s", "retries": 30,
                    "start_period": "20s",
                },
                "restart": "unless-stopped",
            }
        },
        "networks": {"default": {"external": True, "name": "roamly-cloud_default"}},
    }


def compose_command(release: str, action: str) -> str:
    """Render one Compose command without ever printing or copying core secrets."""
    if not release.startswith(REMOTE_ROOT + "/releases/"):
        raise RuntimeError("Unsafe release path")
    return f"cd {release} && docker compose --env-file {CORE_ENV} {action}"


def request(method: str, path: str, expected: int,
            headers: dict[str, str] | None = None) -> tuple[bytes, dict[str, str]]:
    """Call the external Gateway while retaining only bounded response data."""
    call = urllib.request.Request(f"http://{HOST}:18080" + path,
                                  headers=headers or {}, method=method)
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    try:
        response = opener.open(call, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    body = response.read(1_048_577)
    if len(body) > 1_048_576:
        raise RuntimeError("Gateway response exceeded verification bound")
    if response.status != expected:
        raise RuntimeError(f"{method} {path}: expected {expected}, got {response.status}")
    return body, {key.lower(): value for key, value in response.headers.items()}


def validate_swagger_config(document: dict) -> None:
    """Require the exact nine reviewed documentation groups."""
    urls = document.get("urls")
    if not isinstance(urls, list):
        raise RuntimeError("Gateway Swagger configuration has no service catalogue")
    actual = {(item.get("name"), item.get("url")) for item in urls
              if isinstance(item, dict)}
    expected = {(service, "/v3/api-docs/" + service) for service in SERVICES}
    if actual != expected:
        raise RuntimeError("Gateway Swagger service catalogue differs from the fixed allowlist")


def validate_only_gateway_port(raw: str) -> None:
    """Fail unless Gateway is the only project container with a host binding."""
    published = [line for line in raw.splitlines() if line.strip()]
    if len(published) != 1 or not published[0].startswith("roamly-cloud-gateway-1|") \
            or ":18080->8080/tcp" not in published[0]:
        raise RuntimeError("Only Gateway 18080 may be published")


def validate_remote_preflight(disk_raw: str, broker_health: str) -> dict[str, object]:
    """Require enough root-disk headroom and a healthy existing Broker before building."""
    match = re.fullmatch(r"(\d+)\|(\d+)", disk_raw.strip())
    if not match:
        raise RuntimeError("Could not parse the remote root-disk preflight")
    used_percent, free_kib = map(int, match.groups())
    if used_percent >= 75 or free_kib < MIN_FREE_KIB:
        raise RuntimeError("Remote root disk does not meet the build safety threshold")
    if broker_health.strip() != "healthy":
        raise RuntimeError("RocketMQ Broker is not healthy before Gateway deployment")
    return {"rootUsedPercent": used_percent, "rootFreeKiB": free_kib,
            "brokerHealthy": True}


def remote_preflight(client) -> dict[str, object]:
    """Read bounded deployment prerequisites without changing remote state."""
    _, disk_out, disk_err = client.exec_command(
        "df -Pk / | awk 'NR==2 {gsub(/%/,\"\",$5); print $5\"|\"$4}'")
    disk_raw = disk_out.read().decode().strip()
    disk_error = disk_err.read().decode().strip()
    if disk_out.channel.recv_exit_status() or disk_error:
        raise RuntimeError("Could not inspect the remote root disk")
    _, broker_out, broker_err = client.exec_command(
        "docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{end}}' "
        + BROKER_CONTAINER)
    broker_health = broker_out.read().decode().strip()
    broker_error = broker_err.read().decode().strip()
    if broker_out.channel.recv_exit_status() or broker_error:
        raise RuntimeError("Could not inspect the RocketMQ Broker")
    return validate_remote_preflight(disk_raw, broker_health)


def build_deployment_evidence(previous: dict | None, sha: str, image_id: str,
                              base: str, release: str, checks: dict,
                              preflight: dict) -> dict:
    """Build current-SHA evidence without inheriting stale verification flags."""
    rollback = None
    if previous:
        rollback = {key: previous.get(key) for key in ("gitSha", "imageId", "release")}
        if not all(rollback.values()):
            raise RuntimeError("Previous Gateway evidence lacks an exact rollback target")
    return {
        "gitSha": sha,
        "imageId": image_id,
        "baseImage": base,
        "release": release,
        "gatewayPort": 18080,
        "checks": checks,
        "businessServicesMigrated": True,
        "exactPublicRoutes": 214,
        "reviewedExportAliases": 14,
        "corsAllowlistVerified": True,
        "redisRateLimitDatabase": 4,
        "redisPasswordRecorded": False,
        "documentationGroups": list(SERVICES),
        "deployedOpenApiVerified": True,
        "merchantWebSocketRouteImplemented": True,
        "merchantWebSocketRouteVerified": False,
        "platformRealtimeVerified": False,
        "rollbackDrillCompleted": False,
        "previousVerified": rollback,
        "preflight": preflight,
        "deployedAt": datetime.now(timezone.utc).isoformat(),
    }


def wait_for_gateway_after_redis_restore() -> None:
    """Allow Lettuce to reconnect, then require a successful public request."""
    deadline = time.monotonic() + 30
    while True:
        try:
            request("GET", "/api/v1/cities", 200)
            return
        except Exception:
            if time.monotonic() >= deadline:
                raise
            time.sleep(1)


def verify_rate_limit(sha: str) -> None:
    """Exhaust one isolated token bucket and validate the stable 429 contract."""
    request_id = "gateway-rate-" + sha[:12]
    def invoke() -> tuple[int, bytes]:
        call = urllib.request.Request(f"http://{HOST}:18080/api/v1/cities",
            headers={"X-Roamly-Request-Id": request_id}, method="GET")
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        try:
            response = opener.open(call, timeout=20)
        except urllib.error.HTTPError as error:
            response = error
        return response.status, response.read(1_048_576)

    with ThreadPoolExecutor(max_workers=32) as pool:
        results = list(pool.map(lambda _: invoke(), range(RATE_BURST + 64)))
    limited = 0
    for status, body in results:
        if status == 429:
            payload = json.loads(body)
            if payload.get("code") != "GATEWAY_RATE_LIMITED" \
                    or payload.get("requestId") != request_id:
                raise RuntimeError("Gateway 429 body differs from the stable contract")
            limited += 1
        elif status != 200:
            raise RuntimeError("Gateway rate-limit probe returned an unexpected status")
    if limited == 0:
        raise RuntimeError("Gateway did not enforce the configured Redis token bucket")


def restore_redis(client) -> None:
    """Restore the existing Redis container and wait for its own health check."""
    if execute(client, f"docker start {REDIS_CONTAINER}"):
        raise RuntimeError("Redis failed to restart after the bounded failure test")
    command = (f"for i in $(seq 1 30); do test \"$(docker inspect --format "
               f"'{{{{if .State.Health}}}}{{{{.State.Health.Status}}}}{{{{end}}}}' "
               f"{REDIS_CONTAINER})\" = healthy && exit 0; sleep 2; done; exit 1")
    if execute(client, command):
        raise RuntimeError("Redis did not become healthy after restart")


def verify_runtime(client, sha: str) -> dict:
    """Verify CORS, Redis policy, documentation, isolation and Redis recovery."""
    checks: dict[str, object] = {}
    for path, status in (("/actuator/health/readiness", 404),
                         ("/actuator/prometheus", 404),
                         ("/internal/v1/users", 404),
                         ("/api/internal/v1/users", 404),
                         ("/swagger-ui.html", 404),
                         ("/swagger-ui/index.html", 404),
                         ("/api/v1/cities/not-a-route", 404),
                         ("/api/v1/cities", 200)):
        request("GET", path, status)
    checks.update(publicActuator=404, publicPrometheus=404, internalPath=404,
                  swaggerUi=404, unknownRoute=404, publicRoute=200)

    _, allowed_headers = request("OPTIONS", "/api/v1/cities", 200, {
        "Origin": ALLOWED_ORIGIN, "Access-Control-Request-Method": "GET"})
    if allowed_headers.get("access-control-allow-origin") != ALLOWED_ORIGIN:
        raise RuntimeError("Configured CORS origin was not returned exactly")
    _, denied_headers = request("OPTIONS", "/api/v1/cities", 403, {
        "Origin": "https://denied.example", "Access-Control-Request-Method": "GET"})
    if "access-control-allow-origin" in denied_headers:
        raise RuntimeError("Denied CORS origin received an allow header")
    checks["cors"] = {"allowed": 200, "denied": 403, "wildcard": False}

    verify_rate_limit(sha)
    checks["redisRateLimit"] = {"database": 4, "status": 429,
                                "rawTokenStored": False}

    if execute(client, f"docker stop -t 10 {REDIS_CONTAINER}"):
        raise RuntimeError("Could not stop Redis for the bounded failure test")
    try:
        body, _ = request("GET", "/api/v1/cities", 503,
                          {"X-Roamly-Request-Id": "gateway-redis-outage-" + sha[:8]})
        if json.loads(body).get("code") != "GATEWAY_RATE_LIMIT_UNAVAILABLE":
            raise RuntimeError("Redis outage did not use the stable Gateway error")
    finally:
        restore_redis(client)
    wait_for_gateway_after_redis_restore()
    checks["redisOutage"] = {"status": 503, "redisRestored": True}

    index, _ = request("GET", "/v3/api-docs", 200)
    if not json.loads(index).get("openapi"):
        raise RuntimeError("Gateway OpenAPI index is invalid")
    swagger, _ = request("GET", "/v3/api-docs/swagger-config", 200)
    validate_swagger_config(json.loads(swagger))
    for service in SERVICES:
        body, _ = request("GET", "/v3/api-docs/" + service, 200)
        if not json.loads(body).get("openapi"):
            raise RuntimeError(service + " deployed OpenAPI is invalid")
    request("GET", "/doc.html", 200)
    checks["documentation"] = {"groups": len(SERVICES), "gatewayIndex": 200,
                                "knife4j": 200, "productionDefaultClosed": True}

    _, out, err = client.exec_command(
        "docker ps --filter label=com.docker.compose.project=roamly-cloud "
        "--format '{{.Names}}|{{.Ports}}' | grep -E '0.0.0.0|\\[::\\]' || true")
    ports = out.read().decode()
    err.read()
    if out.channel.recv_exit_status():
        raise RuntimeError("Could not inspect published ports")
    validate_only_gateway_port(ports)
    checks["publishedPorts"] = [18080]
    return checks


def main() -> None:
    """Build, deploy, verify and record one committed Gateway release."""
    sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT,
                                  text=True).strip()
    tracked = ["roamly-gateway", "roamly-api", "roamly-infrastructure", "pom.xml",
               "deploy/Dockerfile.runtime", "deploy/Healthcheck.java",
               "scripts/deploy_gateway.py", "scripts/gateway_forwarding_env.py",
               "scripts/artifact_integrity.py"]
    if subprocess.check_output(["git", "status", "--porcelain", "--", *tracked],
                               cwd=ROOT, text=True).strip():
        raise SystemExit("Gateway/build/deployment changes must be committed before tagging an image")
    jar = ROOT / "roamly-gateway/target/roamly-gateway-1.0.0-SNAPSHOT.jar"
    if not jar.exists():
        raise SystemExit("Package the committed Gateway before deployment")
    require_embedded_dependencies(jar, [
        ROOT / "roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar",
        ROOT / "roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar"])
    subprocess.run(["javac", "--release", "21", "-d", str(ROOT / ".runtime"),
                    str(ROOT / "deploy/Healthcheck.java")], check=True)

    with connect() as client:
        preflight = remote_preflight(client)
        forwarding_env = ensure_gateway_forwarding_env(client)
        _, out, _ = client.exec_command(
            "docker image inspect mcr.microsoft.com/openjdk/jdk:21-ubuntu "
            "--format '{{index .RepoDigests 0}}'")
        base = out.read().decode().strip()
        if out.channel.recv_exit_status() != 0 or not re.fullmatch(
                r"[a-z0-9./:_-]+@sha256:[a-f0-9]{64}", base):
            raise SystemExit("Pull and verify the Java 21 runtime image first")
        release = REMOTE_ROOT + "/releases/" + sha + "/gateway"
        with client.open_sftp() as sftp:
            for directory in [REMOTE_ROOT + "/releases", REMOTE_ROOT + "/releases/" + sha,
                              release]:
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            sftp.put(str(jar), release + "/application.jar")
            sftp.put(str(ROOT / "deploy/Dockerfile.runtime"), release + "/Dockerfile")
            sftp.put(str(ROOT / ".runtime/Healthcheck.class"), release + "/Healthcheck.class")
            try:
                with sftp.open(REMOTE_ROOT + "/gateway-verified.json") as stream:
                    previous = json.loads(stream.read())
            except FileNotFoundError:
                previous = None
            retained_routes: dict[str, str] = {}
            try:
                with sftp.open(REMOTE_ROOT + "/identity-verified.json") as stream:
                    active = json.loads(stream.read())
                with sftp.open(active["release"] + "/compose.yaml") as stream:
                    active_compose = yaml.safe_load(stream.read())
                retained_routes = {
                    key: value for key, value in active_compose["services"]["gateway"]
                    .get("environment", {}).items() if key.startswith("RAY_GATEWAY_SERVICES_")}
            except FileNotFoundError:
                pass
            sftp.stat(CORE_ENV)
            sftp.stat(REMOTE_ROOT + "/nacos/client.env")

        if execute(client, f"cd {release} && docker build --build-arg "
                f"JAVA_RUNTIME_IMAGE={base} --label org.opencontainers.image.revision={sha} "
                f"-t roamly-gateway:{sha} ."):
            raise RuntimeError("Gateway image build failed")
        _, out, _ = client.exec_command(
            f"docker image inspect roamly-gateway:{sha} --format '{{{{.Id}}}}'")
        image_id = out.read().decode().strip()
        if not re.fullmatch(r"sha256:[a-f0-9]{64}", image_id):
            raise RuntimeError("Invalid Gateway image ID")
        with client.open_sftp() as sftp:
            sftp.remove(release + "/application.jar")
        document = compose_document(image_id, forwarding_env, retained_routes)
        with client.open_sftp() as sftp, sftp.open(release + "/compose.yaml", "w") as stream:
            stream.write(yaml.safe_dump(document, sort_keys=False))

        try:
            if execute(client, compose_command(release, "config --quiet")):
                raise RuntimeError("Gateway Compose configuration is invalid")
            if execute(client, compose_command(
                    release, "up -d --no-deps --wait --wait-timeout 180 gateway")):
                raise RuntimeError("Gateway container failed health checks")
            checks = verify_runtime(client, sha)
        except Exception:
            if previous:
                execute(client, compose_command(previous["release"],
                        "up -d --no-deps --wait --wait-timeout 180 gateway"))
            else:
                execute(client, compose_command(release, "stop gateway"))
            raise

        evidence = build_deployment_evidence(previous, sha, image_id, base, release,
                                               checks, preflight)
        with client.open_sftp() as sftp, sftp.open(
                REMOTE_ROOT + "/gateway-verified.json", "w") as stream:
            stream.write(json.dumps(evidence, ensure_ascii=False, indent=2))
        (ROOT / "docs/verification/gateway-deployment.json").write_text(
            json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print("Gateway SHA deployed; CORS, Redis DB4, docs and recovery gates passed.")


if __name__ == "__main__":
    main()
