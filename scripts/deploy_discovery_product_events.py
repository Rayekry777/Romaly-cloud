"""Deploy and verify the committed Product -> Discovery incremental event slice.

This is intentionally a fail-closed VM acceptance gate.  It never rewrites the
remote core ``.env``, never removes a volume, and only replaces ``product`` and
``discovery`` containers. Business fixtures are identified by an invocation
UUID and deleted by exact owned keys; committed Inbox rows remain as replay
guards until the Broker retention window expires.

Run only after committing this script and its scoped application sources::

    python scripts/deploy_discovery_product_events.py \
        --confirm-target 192.168.126.129

Already built images may be resumed only with an explicit committed runtime
revision, after the attempt and all three application artifact digests match::

    python scripts/deploy_discovery_product_events.py \
        --confirm-target 192.168.126.129 --resume-built <40-character-runtime-sha>
"""
from __future__ import annotations

import argparse
import contextlib
from datetime import datetime, timedelta, timezone
import hashlib
import ipaddress
import json
from pathlib import Path
import re
import secrets
import shlex
import shutil
import subprocess
import tarfile
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

import pymysql
import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_rocketmq import compose_command as rocketmq_compose_command, wait_registered
from deploy_trade_redemption_confirmation import append_env, target
from remote import HOST, REMOTE_ROOT, connect
from rocketmq_security import SECURITY
from verify_product_draft_create import register, request
from verify_product_draft_update import update_body
from verify_finance_refund_query import verify_refs
from verify_nacos import call as nacos_call
from vm_tunnel import forward


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ("product", "discovery")
CONTAINERS = {name: f"roamly-cloud-{name}-1" for name in SERVICES}
JARS = {name: ROOT / f"roamly-{name}/target/roamly-{name}-1.0.0-SNAPSHOT.jar"
        for name in SERVICES}
EMBEDDED_MODULES = {
    "product": ("roamly-api", "roamly-infrastructure", "roamly-clients"),
    "discovery": ("roamly-api", "roamly-infrastructure"),
}
TOPIC = "roamly-domain-event"
LOGICAL_TOPIC = "roamly.domain-event"
CONSUMER = "roamly-discovery-product"
EVENT_TYPE = "ProductDiscoveryChanged"
ACL_USER = "roamly-discovery-product"
DEAD_LETTER_USER = "roamly-discovery-dead-letter"
EVIDENCE_PATH = ROOT / "docs/verification/discovery-product-events.json"
SOURCES = [
    "roamly-api", "roamly-infrastructure", "roamly-clients", "roamly-product",
    "roamly-discovery", "pom.xml", "deploy/Dockerfile.runtime",
    "deploy/Healthcheck.java", "scripts/deploy_discovery_product_events.py",
    "scripts/test_deploy_discovery_product_events.py", "scripts/artifact_integrity.py",
    "scripts/deploy_rocketmq.py", "scripts/deploy_trade_redemption_confirmation.py",
    "scripts/remote.py", "scripts/rocketmq_security.py", "scripts/vm_tunnel.py",
    "scripts/verify_product_draft_create.py", "scripts/verify_product_draft_update.py",
    "scripts/verify_nacos.py", "scripts/verify_finance_refund_query.py",
]
RUNTIME_SOURCES = (
    "roamly-api", "roamly-infrastructure", "roamly-clients", "roamly-product",
    "roamly-discovery", "pom.xml", "deploy/Dockerfile.runtime", "deploy/Healthcheck.java",
)

FORBIDDEN_REMOTE = tuple(re.compile(pattern, re.I) for pattern in (
    r"docker\s+compose\s+down", r"\bdown\s+-v\b", r"docker\s+volume\s+(?:rm|prune)",
    r"\brm\s+-rf\b", r"(?:^|\s)(?:cp|mv|cat|tee)\s+[^\n]*(?:/core/\.env|/\.env)(?:\s|$)",
    r"docker\s+system\s+prune", r"mysql\s+.*(?:DROP\s+(?:DATABASE|TABLE)|TRUNCATE)",
    r"docker\s+(?:builder|image)\s+(?:prune|rm)\b",
))
SECRET_OUTPUT = re.compile(
    r"(?i)(?:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY\s*=|"
    r"SECRET(?:_KEY)?\s*=|PASSWORD\s*=|accessKey\s*[:=]|secretKey\s*[:=])")


def guard_remote_command(command: str) -> str:
    """Reject broad/destructive commands before they reach the authorized VM."""
    if not command or any(pattern.search(command) for pattern in FORBIDDEN_REMOTE):
        raise ValueError("Unsafe remote command rejected")
    return command


def verify_application_artifacts():
    """Check actual service reactor dependencies without requiring undeclared libraries."""
    for name, jar in JARS.items():
        dependencies = [ROOT / f"{module}/target/{module}-1.0.0-SNAPSHOT.jar"
                        for module in EMBEDDED_MODULES[name]]
        require_embedded_dependencies(jar, dependencies)


def validate_resume_revision(runtime_sha: str, tool_sha: str):
    """Allow a committed ancestor only when every runtime source is byte-identical."""
    if not re.fullmatch(r"[a-f0-9]{40}", runtime_sha) or not re.fullmatch(r"[a-f0-9]{40}", tool_sha):
        raise RuntimeError("Resume requires exact lowercase40-character Git revisions")
    if subprocess.run(["git", "merge-base", "--is-ancestor", runtime_sha, tool_sha],
                      cwd=ROOT, capture_output=True).returncode:
        raise RuntimeError("Resume runtime revision is not an ancestor of the verifier HEAD")
    if subprocess.run(["git", "diff", "--quiet", runtime_sha, tool_sha, "--", *RUNTIME_SOURCES],
                      cwd=ROOT, capture_output=True).returncode:
        raise RuntimeError("Runtime sources changed after the prepared image revision")


def validate_resume_attempt(value: dict, runtime_sha: str, release: str):
    if value.get("gitSha") != runtime_sha or value.get("release") != release \
            or value.get("failureStage") != "POST_BUILD_RUNTIME_PREFLIGHT" \
            or value.get("applicationUpdateStarted") is not False \
            or value.get("aclUpdateStarted") is not False \
            or value.get("previousReleasesRestored") is not True:
        raise RuntimeError("Resume requires a same-revision post-build attempt with no ACL/application update")


def find_resume_attempt(runtime_sha: str) -> Path:
    release = f"{REMOTE_ROOT}/releases/{runtime_sha}/discovery-product-events"
    candidates = []
    for path in (ROOT / "docs/verification").glob("discovery-product-events-attempt-*.json"):
        value = json.loads(path.read_text(encoding="utf-8"))
        if value.get("gitSha") == runtime_sha and value.get("failureStage") == "POST_BUILD_RUNTIME_PREFLIGHT":
            candidates.append((value.get("verifiedAt", ""), path, value))
    if not candidates:
        raise RuntimeError("No same-revision post-build runtime-gate attempt exists for resume")
    _, path, value = max(candidates, key=lambda item: (item[0], item[1].name))
    validate_resume_attempt(value, runtime_sha, release)
    return path


def hash_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        while block := stream.read(1024 * 1024):
            digest.update(block)
    return digest.hexdigest()


def remote_file_sha256(ssh, path: str) -> str:
    value = quiet(ssh, "sha256sum " + shlex.quote(path)).split()[0]
    if not re.fullmatch(r"[a-f0-9]{64}", value):
        raise RuntimeError("Remote application artifact checksum has an invalid shape")
    return value


def image_file_sha256(ssh, image_id: str, service: str, path: str,
                      expected_name: str, maximum_size: int) -> str:
    """Hash one file from a never-started, network-none image without disk copies."""
    if service not in SERVICES or not re.fullmatch(r"sha256:[a-f0-9]{64}", image_id):
        raise RuntimeError("Invalid prepared image identity")
    if path not in ("/app/application.jar", "/app/Healthcheck.class") \
            or expected_name not in ("application.jar", "Healthcheck.class"):
        raise RuntimeError("Invalid prepared image artifact path")
    name = "roamly-resume-" + service + "-" + secrets.token_hex(5)
    created, primary = None, None
    try:
        candidate = quiet(ssh, f"docker create --name {name} --network none --read-only "
                          f"--entrypoint java {image_id} -version")
        if not re.fullmatch(r"[a-f0-9]{64}", candidate):
            raise RuntimeError("Offline artifact container ID is invalid")
        created = candidate
        state = quiet(ssh, "docker inspect --format "
            "'{{.Image}}|{{.State.Running}}|{{.State.Status}}|{{.HostConfig.NetworkMode}}|{{.HostConfig.ReadonlyRootfs}}' "
            + created).split("|")
        if state != [image_id, "false", "created", "none", "true"]:
            raise RuntimeError("Prepared artifact container is not never-started/network-none/read-only")
        command = guard_remote_command(f"docker cp {created}:{path} -")
        _, output, error = ssh.exec_command(command, timeout=300)
        try:
            digest, file_count = None, 0
            with tarfile.open(fileobj=output, mode="r|*") as archive:
                for member in archive:
                    if not member.isfile() or Path(member.name).name != expected_name \
                            or member.size > maximum_size:
                        raise RuntimeError("Prepared application TAR stream has an unexpected member")
                    file_count += 1
                    hashed = hashlib.sha256()
                    stream = archive.extractfile(member)
                    while block := stream.read(1024 * 1024):
                        hashed.update(block)
                    digest = hashed.hexdigest()
            output.read()
            error.read()
            if output.channel.recv_exit_status() or file_count != 1 or digest is None:
                raise RuntimeError("Prepared image application checksum could not be read")
            return digest
        finally:
            # End an interrupted TAR transfer before deleting its exact stopped
            # container. Resource-close errors must not hide checksum failures.
            with contextlib.suppress(Exception):
                output.channel.close()
    except BaseException as failure:
        primary = failure
        raise
    finally:
        if created is not None:
            try:
                quiet(ssh, "docker rm " + created)
            except Exception as cleanup_error:
                if primary is not None and hasattr(primary, "add_note"):
                    primary.add_note("Exact offline resume container cleanup failed: " + type(cleanup_error).__name__)
                else:
                    raise RuntimeError("Exact offline resume container cleanup failed") from cleanup_error


def image_jar_sha256(ssh, image_id: str, service: str) -> str:
    """Hash the application JAR from a never-started prepared image."""
    return image_file_sha256(ssh, image_id, service, "/app/application.jar",
                             "application.jar", 1024 ** 3)


def image_runtime_metadata(ssh, image_id: str, runtime_sha: str, base_image: str,
                           verified_reference_image: str) -> dict:
    """Verify bounded immutable-image metadata without reading its environment."""
    template = ("{{json .Config.Entrypoint}}|{{json .Config.Cmd}}|"
                "{{json .Config.Healthcheck}}|{{.Config.WorkingDir}}|{{.Config.User}}|"
                "{{index .Config.Labels \"org.opencontainers.image.revision\"}}|"
                "{{json .RootFS.Layers}}")
    values = quiet(ssh, "docker image inspect --format " + shlex.quote(template)
                   + " " + shlex.quote(image_id)).split("|", 6)
    if len(values) != 7:
        raise RuntimeError("Prepared image metadata has an invalid shape")
    entrypoint, command, healthcheck = map(json.loads, values[:3])
    layers = json.loads(values[6])
    if entrypoint != ["java", "-jar", "/app/application.jar"] or command is not None \
            or healthcheck is not None or values[3] != "/app" or values[4] != "10001:10001" \
            or values[5] != runtime_sha:
        raise RuntimeError("Prepared image runtime configuration or revision label differs")
    base_method = "immutable-base-digest"
    try:
        base_layers = json.loads(quiet(
            ssh, "docker image inspect --format '{{json .RootFS.Layers}}' "
            + shlex.quote(base_image)))
    except RuntimeError:
        if not re.fullmatch(r"sha256:[a-f0-9]{64}", verified_reference_image or ""):
            raise RuntimeError("Verified base reference image identity is invalid")
        reference_layers = json.loads(quiet(
            ssh, "docker image inspect --format '{{json .RootFS.Layers}}' "
            + shlex.quote(verified_reference_image)))
        if not isinstance(reference_layers, list):
            raise RuntimeError("Verified base reference layers have an invalid shape")
        common = []
        for candidate_layer, reference_layer in zip(layers, reference_layers):
            if candidate_layer != reference_layer:
                break
            common.append(candidate_layer)
        # The verified Gateway and prepared service images use the same immutable
        # base pointer but have distinct application layers. Three base layers is
        # the observed shape for this pinned JDK and avoids accepting a trivial
        # shared scratch/config layer.
        if len(common) < 3 or len(layers) <= len(common) or len(reference_layers) <= len(common):
            raise RuntimeError("Prepared image and verified Gateway do not share a bounded base layer prefix")
        base_layers = common
        base_method = "verified-gateway-common-prefix"
    if not isinstance(layers, list) or not isinstance(base_layers, list) \
            or layers[:len(base_layers)] != base_layers or len(layers) <= len(base_layers):
        raise RuntimeError("Prepared image does not extend the verified immutable base image")
    return {"revision": values[5], "baseLayerCount": len(base_layers),
            "imageLayerCount": len(layers), "entrypointVerified": True,
            "workingDirectoryVerified": True, "runtimeUserVerified": True,
            "baseVerificationMethod": base_method}


def prepared_image_ids(attempt: dict) -> dict:
    """Read exact prepared image identities from the failed post-build observation."""
    result = attempt.get("postFailureObservation", {}).get("preparedImageIds")
    if not isinstance(result, dict) or set(result) != set(SERVICES) \
            or not all(re.fullmatch(r"sha256:[a-f0-9]{64}", value or "")
                       for value in result.values()):
        raise RuntimeError("Resume attempt does not bind both exact prepared image IDs")
    return result


def verify_built_release(ssh, runtime_sha: str, release: str, attempt_path: Path,
                         base_image: str, verified_reference_image: str) -> tuple[dict, dict]:
    """Require local, uploaded and exact-tag image artifacts all to have the same SHA256."""
    if release != f"{REMOTE_ROOT}/releases/{runtime_sha}/discovery-product-events":
        raise RuntimeError("Resume release path does not match its exact runtime revision")
    if not attempt_path.resolve().is_relative_to((ROOT / "docs/verification").resolve()):
        raise RuntimeError("Resume attempt must belong to this repository verification directory")
    attempt = json.loads(attempt_path.read_text(encoding="utf-8"))
    validate_resume_attempt(attempt, runtime_sha, release)
    expected_images = prepared_image_ids(attempt)
    healthcheck_digest = hash_file(ROOT / ".runtime/Healthcheck.class")
    images, services = {}, {}
    for name in SERVICES:
        local_digest = hash_file(JARS[name])
        remote_digest = remote_file_sha256(ssh, release + "/" + name + "/application.jar")
        if local_digest != remote_digest:
            raise RuntimeError(name + " local target and prepared remote JAR checksums differ")
        tag = f"roamly-{name}:{runtime_sha}"
        image_id = quiet(ssh, f"docker image inspect {tag} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r"sha256:[a-f0-9]{64}", image_id):
            raise RuntimeError(name + " exact runtime image tag does not exist")
        if image_id != expected_images[name]:
            raise RuntimeError(name + " exact runtime tag no longer references the prepared image ID")
        image_digest = image_jar_sha256(ssh, image_id, name)
        if image_digest != local_digest:
            raise RuntimeError(name + " prepared image JAR checksum differs from local/uploaded artifact")
        image_healthcheck_digest = image_file_sha256(
            ssh, image_id, name, "/app/Healthcheck.class", "Healthcheck.class", 1024 ** 2)
        if image_healthcheck_digest != healthcheck_digest:
            raise RuntimeError(name + " prepared image healthcheck checksum differs")
        metadata = image_runtime_metadata(
            ssh, image_id, runtime_sha, base_image, verified_reference_image)
        images[name] = image_id
        services[name] = {"tag": tag, "imageId": image_id, "localJarSha256": local_digest,
                          "remoteJarSha256": remote_digest, "imageJarSha256": image_digest,
                          "healthcheckSha256": image_healthcheck_digest,
                          "preparedImageIdBound": True, **metadata,
                          "offlineContainerNeverStarted": True, "offlineContainerRemoved": True}
    return images, {"verified": True, "attemptEvidence": str(attempt_path.relative_to(ROOT)).replace("\\", "/"),
                    "provenanceMethod": "attempt-bound imageId + revision/base/runtime metadata + artifact digests",
                    "ociRevisionLabelVerified": True, "baseImageVerified": True,
                    "runtimeConfigurationVerified": True, "services": services}


def classify_first_deployment(manifest_present: bool, container_present: bool) -> bool:
    """A first deploy has neither a verified pointer nor an existing container."""
    if manifest_present != container_present:
        raise RuntimeError("Discovery verified pointer/container state drift requires review")
    return not manifest_present


def discovery_exists(ssh) -> bool:
    names = quiet(ssh, "docker ps -a --filter name=roamly-cloud-discovery-1 --format '{{.Names}}'")
    return CONTAINERS["discovery"] in names.splitlines()


def remove_created_discovery(ssh, image: str, creation_attempted: bool):
    """Remove only this run's newly created app container; never its image/database/volumes."""
    if not discovery_exists(ssh):
        return
    if not creation_attempted:
        raise RuntimeError("Refusing to remove an unowned Discovery container")
    state = container_state(ssh, CONTAINERS["discovery"])
    if state["image"] != image or state.get("composeProject") != "roamly-cloud" \
            or state.get("composeService") != "discovery":
        raise RuntimeError("New Discovery container ownership does not match this run")
    quiet(ssh, "docker stop " + CONTAINERS["discovery"])
    quiet(ssh, "docker rm " + CONTAINERS["discovery"])
    if discovery_exists(ssh):
        raise AssertionError("First-deploy Discovery container did not return to absent")


def restore_previous_state(ssh, previous: dict, current: dict, images: dict,
                           first_deployment: bool, discovery_creation_attempted: bool) -> dict:
    """Restore product's verified image and Discovery's actual prior image-or-absent state."""
    failed = []
    for name in SERVICES:
        try:
            if name == "discovery" and first_deployment:
                remove_created_discovery(ssh, images["discovery"], discovery_creation_attempted)
            else:
                target(ssh, previous[name], name)
                state = container_state(ssh, CONTAINERS[name])
                if state["image"] != current[name]["imageId"] or state["health"] != "healthy":
                    raise AssertionError("Previous application image was not restored")
        except Exception:
            failed.append(name)
    if not failed:
        try:
            wait_services(ssh, ("product",) if first_deployment else SERVICES)
        except Exception:
            failed.append("service-health")
    if failed:
        failure = RuntimeError("Previous application state recovery failed: " + ",".join(failed))
        failure.restoreFailures = failed
        raise failure
    result = {"productOldShaHealthy": True,
              "discoveryPreviousAbsentRestored": first_deployment}
    if not first_deployment:
        result["discoveryOldShaHealthy"] = True
    return result


def quiet(ssh, command: str, timeout: int = 300) -> str:
    """Capture bounded output without echoing commands, credentials, or raw SDK errors."""
    guard_remote_command(command)
    _, out, err = ssh.exec_command(command, timeout=timeout)
    stdout = out.read().decode("utf-8", errors="replace")
    stderr = err.read().decode("utf-8", errors="replace")
    status = out.channel.recv_exit_status()
    combined = stdout + "\n" + stderr
    if SECRET_OUTPUT.search(combined):
        raise RuntimeError("Remote command emitted secret-shaped material; output withheld")
    if status:
        safe = re.sub(r"[^A-Za-z0-9 _./:-]", "?", (stderr or stdout)[-500:])
        raise RuntimeError(f"Remote command failed with exit {status}: {safe}")
    return stdout.strip()


def container_network_ip(ssh, container: str) -> str:
    """Read only the container IP through a bounded formatted inspect."""
    if not re.fullmatch(r"roamly-cloud-[a-z0-9-]+-1", container):
        raise ValueError("Unexpected container name")
    value = quiet(ssh, "docker inspect --format "
                  "'{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "
                  + shlex.quote(container))
    ipaddress.ip_address(value)
    return value


def wait_services(ssh, names, timeout=120):
    """Require exactly one healthy Nacos instance at each current container IP."""
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + "/nacos/client.env") as stream:
        credentials = dict(line.split("=", 1) for line in stream.read().decode().splitlines()
                           if "=" in line)
    expected = {name: container_network_ip(ssh, CONTAINERS[name]) for name in names}
    deadline = time.monotonic() + timeout
    with forward(ssh, container_network_ip(ssh, "roamly-cloud-nacos-1"), 8848) as port:
        base = f"http://127.0.0.1:{port}/nacos"
        _, login = nacos_call(base, "POST", "/v3/auth/user/login",
                              {"username": credentials["NACOS_USERNAME"],
                               "password": credentials["NACOS_PASSWORD"]})
        pending = set(names)
        while pending and time.monotonic() < deadline:
            for name in list(pending):
                query = urllib.parse.urlencode({"serviceName": "roamly-" + name,
                    "groupName": "ROAMLY", "namespaceId": "roamly-dev", "healthyOnly": "true"})
                _, instances = nacos_call(base, "GET", "/v1/ns/instance/list?" + query,
                                          token=login["accessToken"])
                hosts = [item for item in instances.get("hosts", []) if item.get("healthy")]
                if len(hosts) == 1 and hosts[0].get("ip") == expected[name] \
                        and hosts[0].get("port") == 8080:
                    pending.remove(name)
            if pending:
                time.sleep(2)
    if pending:
        raise RuntimeError("Current instances not exclusively discoverable: "
                           + ",".join(sorted(pending)))
    time.sleep(3)


def actual_service_openapi(ssh, service: str) -> dict:
    with forward(ssh, container_network_ip(ssh, CONTAINERS[service]), 8080) as port:
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/v3/api-docs", timeout=20) as response:
            return json.loads(response.read())


def evidence_skeleton(git_sha: str, release: str, previous: dict[str, str | None]) -> dict:
    """Stable evidence contract written only after all gates and cleanup pass."""
    return {
        "schemaVersion": 1,
        "scope": "PRODUCT_LOCAL_BUSINESS_WRITES_TO_DISCOVERY",
        "gitSha": git_sha,
        "verifiedAt": None,
        "target": {"host": HOST, "gatewayPort": 18080, "services": list(SERVICES)},
        "release": release,
        "previousReleases": dict(previous),
        "discoveryDeployment": {"firstDeployment": False, "previousAbsent": False},
        "imageIds": {},
        "migrations": {"product": "V2", "discovery": "V4", "v3V4StructureVerified": False},
        "acl": {"account": ACL_USER, "topic": TOPIC, "group": CONSUMER,
                "subscribeAllowed": False, "publishDenied": False,
                "crossTopicDenied": False, "crossGroupDenied": False,
                "administrationDenied": False, "credentialsExposed": False},
        "transport": {"logicalTopic": LOGICAL_TOPIC, "physicalTopic": TOPIC,
                      "brokerAccepted": False, "outboxConfirmed": False,
                      "inboxConsumed": False, "projectionApplied": False,
                      "source": "PRODUCT_PUBLIC_BUSINESS_API",
                      "localBusinessWriteVerified": False,
                      "fullTransactionBranchVerified": False},
        "transactionBranch": {"xidInitiallyUnknown": False,
                              "unknownNotPublished": False,
                              "explicitCommitResolved": False,
                              "terminalTcRecoveryVerified": False,
                              "ambiguousTcStateHeldUnknown": False,
                              "verified": False},
        "idempotency": {"duplicateEventIdDeduplicated": False,
                        "staleAggregateVersionRejected": False,
                        "sameVersionOlderOccurredAtRejected": False,
                        "sameVersionNewerOccurredAtApplied": False,
                        "inboxEffectFailureRolledBack": False},
        "recovery": {"consumerRestartVerified": False,
                     "consumerOutageCatchupVerified": False,
                     "brokerOutageOutboxRetentionVerified": False,
                     "brokerRecoveryVerified": False},
        "documentation": {"productOpenApi": False, "discoveryOpenApi": False,
                          "productKnife4j": False, "discoveryKnife4j": False,
                          "gatewayInternalDenied": False},
        "isolation": {"onlyGatewayPublished": False, "publishedPorts": [18080],
                      "readOnlyRoots": False, "unrelatedContainersUnchanged": False},
        "rollback": {"productOldShaHealthy": False, "productOldContractVerified": False,
                     "discoveryPreviousAbsentRestored": False, "currentShaRestored": False,
                     "databaseDowngraded": False, "volumesRemoved": False},
        "cleanup": {"exactFixtureIdsOnly": True, "ownedBusinessRowsRemaining": None,
                    "outboxRowsRemaining": None,
                    "brokerMessagesRetainedUntilPolicyExpiry": True,
                    "inboxReplayGuardsRetained": None,
                    "auditInboxReplayGuardsRetained": None,
                    "manualReplayCanRecreateProjection": False},
        "checks": [], "allPassed": False,
        "notVerified": ["Seata XID transaction-branch VM verification",
                        "merchant ShopStatusChanged incremental projection",
                        "custom dead-letter replay", "power loss", "multi-broker failover", "TLS"],
    }


def discovery_service(image: str, acl_env: str, dead_letter_env: str) -> dict:
    """Private discovery container; the only host port remains Gateway 18080."""
    return {
        "image": image, "pull_policy": "never", "mem_limit": "512m",
        "env_file": [f"{REMOTE_ROOT}/core/.env", f"{REMOTE_ROOT}/nacos/client.env",
                     acl_env, dead_letter_env],
        "environment": {
            "JAVA_TOOL_OPTIONS": "-XX:MaxRAMPercentage=65 -XX:+ExitOnOutOfMemoryError "
                                 "-Duser.home=/tmp -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8",
            "SPRING_PROFILES_ACTIVE": "dev,discovery", "DB_HOST": "mysql",
            "DISCOVERY_DB_PASSWORD": "${DISCOVERY_DB_PASSWORD:?}",
            "RAY_DISCOVERY_EVENTS_ENABLED": "true", "OTEL_SERVICE_NAME": "roamly-discovery",
            "OTEL_RESOURCE_ATTRIBUTES": "deployment.environment=test",
            "MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT": "http://alloy:4318/v1/traces",
            "MANAGEMENT_TRACING_EXPORT_ENABLED": "true",
            "MANAGEMENT_TRACING_EXPORT_OTLP_ENABLED": "true",
            "MANAGEMENT_TRACING_SAMPLING_PROBABILITY": "1.0",
            "MANAGEMENT_TRACING_PROPAGATION_TYPE": "W3C",
        },
        "read_only": True, "tmpfs": ["/tmp:rw,noexec,nosuid,size=64m"],
        "cap_drop": ["ALL"], "security_opt": ["no-new-privileges:true"],
        "healthcheck": {"test": ["CMD", "java", "-Xmx32m", "-cp", "/app", "Healthcheck"],
                        "interval": "5s", "timeout": "3s", "retries": 40,
                        "start_period": "25s"},
        "restart": "unless-stopped",
    }


ACL_PROBE_SOURCE = r'''import java.nio.file.*;
import java.util.*;
import org.apache.rocketmq.acl.common.*;
import org.apache.rocketmq.client.ClientConfig;
import org.apache.rocketmq.client.consumer.*;
import org.apache.rocketmq.client.producer.*;
import org.apache.rocketmq.common.message.*;
import org.apache.rocketmq.remoting.protocol.body.*;
import org.apache.rocketmq.remoting.protocol.subscription.SubscriptionGroupConfig;
import org.apache.rocketmq.tools.admin.DefaultMQAdminExt;

public final class DiscoveryAclProbe {
  static final String NS="rocketmq-nameserver:9876", BROKER="rocketmq-broker:10911";
  static final String USER="roamly-discovery-product", TOPIC="roamly-domain-event";
  static final String DUSER="roamly-discovery-dead-letter", DTOPIC="roamly-dead-letter";
  static final String GROUP="roamly-discovery-product";
  static Map<String,String> read(String path) throws Exception {
    Map<String,String> result=new HashMap<>();
    for(String raw:Files.readAllLines(Path.of(path))){
      String line=raw.trim(); if(line.isEmpty()||line.startsWith("#"))continue;
      int p=line.indexOf('='); if(p<0)p=line.indexOf(':');
      if(p>0)result.put(line.substring(0,p).trim(),line.substring(p+1).trim());
    } return result;
  }
  static AclClientRPCHook hook(String key,String secret){return new AclClientRPCHook(new SessionCredentials(key,secret));}
  static <T extends ClientConfig> T config(T c){c.setNamesrvAddr(NS);c.setInstanceName("discovery-acl-"+UUID.randomUUID());c.setVipChannelEnabled(false);return c;}
  static void setup(Map<String,String>a,Map<String,String>d,Map<String,String>x)throws Exception{
    DefaultMQAdminExt admin=config(new DefaultMQAdminExt(hook(a.get("accessKey"),a.get("secretKey")),5000)); admin.start();
    try{
      SubscriptionGroupConfig cfg=new SubscriptionGroupConfig();cfg.setGroupName(GROUP);admin.createAndUpdateSubscriptionGroupConfig(BROKER,cfg);
      UserInfo existing=admin.getUser(BROKER,USER);
      if(existing==null)admin.createUser(BROKER,UserInfo.of(USER,d.get("RAY_DISCOVERY_ROCKETMQ_SECRET_KEY"),"Normal","Enable"));
      else if(!d.get("RAY_DISCOVERY_ROCKETMQ_SECRET_KEY").equals(existing.getPassword())||!"Normal".equalsIgnoreCase(existing.getUserType())||!"Enable".equalsIgnoreCase(existing.getUserStatus()))throw new IllegalStateException("user drift");
      AclInfo desired=new AclInfo();desired.setSubject("User:"+USER);AclInfo.PolicyInfo policy=new AclInfo.PolicyInfo();policy.setPolicyType("Custom");
      List<AclInfo.PolicyEntryInfo> entries=new ArrayList<>();
      for(String resource:List.of("Topic:"+TOPIC,"Group:"+GROUP)){AclInfo.PolicyEntryInfo e=new AclInfo.PolicyEntryInfo();e.setResource(resource);e.setActions(new ArrayList<>(List.of("Sub")));e.setDecision("Allow");entries.add(e);}policy.setEntries(entries);desired.setPolicies(List.of(policy));
      AclInfo old=admin.getAcl(BROKER,"User:"+USER);if(old==null)admin.createAcl(BROKER,desired);else{
        Set<String> actual=new TreeSet<>();for(var p:old.getPolicies())for(var e:p.getEntries())actual.add(e.getResource()+"="+String.join(",",e.getActions()).toLowerCase()+"="+e.getDecision().toLowerCase());
        Set<String> expected=Set.of("Topic:"+TOPIC+"=sub=allow","Group:"+GROUP+"=sub=allow");if(!actual.equals(expected))throw new IllegalStateException("acl drift");
      }
      UserInfo dead=admin.getUser(BROKER,DUSER);
      if(dead==null)admin.createUser(BROKER,UserInfo.of(DUSER,x.get("RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_SECRET_KEY"),"Normal","Enable"));
      else if(!x.get("RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_SECRET_KEY").equals(dead.getPassword()))throw new IllegalStateException("dead-letter user drift");
      AclInfo da=new AclInfo();da.setSubject("User:"+DUSER);AclInfo.PolicyInfo dp=new AclInfo.PolicyInfo();dp.setPolicyType("Custom");AclInfo.PolicyEntryInfo de=new AclInfo.PolicyEntryInfo();de.setResource("Topic:"+DTOPIC);de.setActions(new ArrayList<>(List.of("Pub")));de.setDecision("Allow");dp.setEntries(List.of(de));da.setPolicies(List.of(dp));AclInfo oldDa=admin.getAcl(BROKER,"User:"+DUSER);if(oldDa==null)admin.createAcl(BROKER,da);else{Set<String>actual=new TreeSet<>();for(var p:oldDa.getPolicies())for(var e:p.getEntries())actual.add(e.getResource()+"="+String.join(",",e.getActions()).toLowerCase()+"="+e.getDecision().toLowerCase());if(!actual.equals(Set.of("Topic:"+DTOPIC+"=pub=allow")))throw new IllegalStateException("dead-letter acl drift");}
    }finally{admin.shutdown();}
  }
  interface Attempt{void run()throws Exception;}
  static int code(Throwable failure){for(Throwable value=failure;value!=null;value=value.getCause()){if(value instanceof org.apache.rocketmq.client.exception.MQBrokerException broker)return broker.getResponseCode();if(value instanceof org.apache.rocketmq.client.exception.MQClientException client&&client.getResponseCode()==16)return 16;}return -1;}
  static void denied(Attempt a)throws Exception{try{a.run();throw new IllegalStateException("operation allowed");}catch(Exception expected){if(code(expected)!=16)throw expected;}}
  static void verify(Map<String,String>d,Map<String,String>x)throws Exception{
    var h=hook(d.get("RAY_DISCOVERY_ROCKETMQ_ACCESS_KEY"),d.get("RAY_DISCOVERY_ROCKETMQ_SECRET_KEY"));
    DefaultMQPullConsumer allowed=config(new DefaultMQPullConsumer(GROUP,h));allowed.start();try{allowed.pull(new MessageQueue(TOPIC,"roamly-broker",0),"*",0,1);}finally{allowed.shutdown();}
    DefaultMQProducer writer=config(new DefaultMQProducer("discovery-denied",h));writer.setRetryTimesWhenSendFailed(0);writer.start();try{denied(()->writer.send(new Message(TOPIC,"denied".getBytes())));}finally{writer.shutdown();}
    DefaultMQPullConsumer otherTopic=config(new DefaultMQPullConsumer(GROUP,h));otherTopic.start();try{denied(()->otherTopic.pull(new MessageQueue("roamly-realtime-event","roamly-broker",0),"*",0,1));}finally{otherTopic.shutdown();}
    DefaultMQPullConsumer otherGroup=config(new DefaultMQPullConsumer("discovery-cross-group-denied",h));otherGroup.start();try{denied(()->otherGroup.pull(new MessageQueue(TOPIC,"roamly-broker",0),"*",0,1));}finally{otherGroup.shutdown();}
    DefaultMQAdminExt admin=config(new DefaultMQAdminExt(h,5000));admin.start();try{denied(()->admin.getAcl(BROKER,"User:"+USER));}finally{admin.shutdown();}
    var dh=hook(x.get("RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_ACCESS_KEY"),x.get("RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_SECRET_KEY"));
    DefaultMQProducer deadWriter=config(new DefaultMQProducer("discovery-dead-letter-probe",dh));deadWriter.start();try{if(deadWriter.send(new Message(DTOPIC,"InfrastructureVerification","probe".getBytes())).getSendStatus()!=SendStatus.SEND_OK)throw new IllegalStateException("dead-letter send");denied(()->deadWriter.send(new Message(TOPIC,"denied".getBytes())));}finally{deadWriter.shutdown();}
    DefaultMQPullConsumer deadReader=config(new DefaultMQPullConsumer("discovery-dead-letter-read-denied",dh));deadReader.start();try{denied(()->deadReader.pull(new MessageQueue(DTOPIC,"roamly-broker",0),"*",0,1));}finally{deadReader.shutdown();}
  }
  static void productWrite(Map<String,String>p)throws Exception{
    var h=hook(p.get("RAY_ROCKETMQ_AUDIT_ACCESS_KEY"),p.get("RAY_ROCKETMQ_AUDIT_SECRET_KEY"));
    DefaultMQProducer writer=config(new DefaultMQProducer("roamly-product-preflight-"+UUID.randomUUID(),h));
    writer.setRetryTimesWhenSendFailed(0);writer.setSendMsgTimeout(3000);writer.start();
    try{
      Message message=new Message(TOPIC,"InfrastructureVerification","discovery-preflight".getBytes());
      message.setKeys(UUID.randomUUID().toString());SendResult result=writer.send(message);
      if(result==null||result.getSendStatus()!=SendStatus.SEND_OK)throw new IllegalStateException("broker not writable");
    }finally{writer.shutdown();}
  }
  public static void main(String[]args){try{
    if("product".equals(args[0]))productWrite(read("/run/roamly/product.env"));
    else{Map<String,String>d=read("/run/roamly/discovery.env"),x=read("/run/roamly/dead-letter.env");if("setup".equals(args[0]))setup(read("/run/roamly/admin.yml"),d,x);else verify(d,x);}
    System.out.println("ROAMLY_DISCOVERY_ACL_RESULT PASS");
  }catch(Exception e){System.err.println("ROAMLY_DISCOVERY_ACL_RESULT FAIL "+e.getClass().getSimpleName());System.exit(1);}}
}'''


def ensure_discovery_acl(ssh, release: str, broker_image: str) -> tuple[str, str]:
    """Create-once credentials, exact Sub-only ACL, and a role-specific env file."""
    directory = SECURITY
    secret_path = directory + "/discovery-product.secret"
    env_path = directory + "/discovery-product.env"
    dead_secret_path = directory + "/roamly-discovery-dead-letter.secret"
    dead_env_path = directory + "/roamly-discovery-dead-letter.env"
    with ssh.open_sftp() as sftp:
        if sftp.stat(directory).st_mode & 0o077:
            raise RuntimeError("RocketMQ security directory must remain mode 700")
        try:
            with sftp.open(secret_path) as stream:
                secret = stream.read().decode().strip()
            if not re.fullmatch(r"[0-9a-f]{64}", secret):
                raise RuntimeError("Invalid existing discovery credential")
        except FileNotFoundError:
            secret = secrets.token_hex(32)
            with sftp.open(secret_path, "wx") as stream:
                sftp.chmod(secret_path, 0o600); stream.write(secret + "\n")
        expected = ("RAY_DISCOVERY_ROCKETMQ_NAMESRV_ADDR=rocketmq-nameserver:9876\n"
                    "RAY_DISCOVERY_ROCKETMQ_ACCESS_KEY=" + ACL_USER + "\n"
                    "RAY_DISCOVERY_ROCKETMQ_SECRET_KEY=" + secret + "\n")
        try:
            with sftp.open(env_path) as stream:
                if stream.read().decode() != expected:
                    raise RuntimeError("Existing discovery RocketMQ env differs; refusing overwrite")
        except FileNotFoundError:
            with sftp.open(env_path, "wx") as stream:
                sftp.chmod(env_path, 0o444); stream.write(expected)
        if sftp.stat(env_path).st_mode & 0o777 != 0o444:
            raise RuntimeError("Discovery RocketMQ env must be 0444 inside private directory")
        try:
            with sftp.open(dead_secret_path) as stream:
                dead_secret = stream.read().decode().strip()
            if not re.fullmatch(r"[0-9a-f]{64}", dead_secret):
                raise RuntimeError("Invalid existing discovery dead-letter credential")
        except FileNotFoundError:
            dead_secret = secrets.token_hex(32)
            with sftp.open(dead_secret_path, "wx") as stream:
                sftp.chmod(dead_secret_path, 0o600); stream.write(dead_secret + "\n")
        dead_expected = (
            "RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_NAMESRV_ADDR=rocketmq-nameserver:9876\n"
            "RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_ACCESS_KEY=" + DEAD_LETTER_USER + "\n"
            "RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_SECRET_KEY=" + dead_secret + "\n")
        try:
            with sftp.open(dead_env_path) as stream:
                if stream.read().decode() != dead_expected:
                    raise RuntimeError("Existing discovery dead-letter env differs; refusing overwrite")
        except FileNotFoundError:
            with sftp.open(dead_env_path, "wx") as stream:
                sftp.chmod(dead_env_path, 0o444); stream.write(dead_expected)
        if sftp.stat(dead_env_path).st_mode & 0o777 != 0o444:
            raise RuntimeError("Discovery dead-letter env must remain 0444")
        with sftp.open(release + "/DiscoveryAclProbe.java", "w") as stream:
            stream.write(ACL_PROBE_SOURCE)
    mounts = (f"--mount type=bind,source={release}/DiscoveryAclProbe.java,target=/work/DiscoveryAclProbe.java,readonly "
              f"--mount type=bind,source={SECURITY}/tools.yml,target=/run/roamly/admin.yml,readonly "
              f"--mount type=bind,source={SECURITY}/product-audit.env,target=/run/roamly/product.env,readonly "
              f"--mount type=bind,source={env_path},target=/run/roamly/discovery.env,readonly "
              f"--mount type=bind,source={dead_env_path},target=/run/roamly/dead-letter.env,readonly ")
    base = ("docker run --rm --network roamly-cloud_default --memory 384m --read-only "
            "--cap-drop ALL --security-opt no-new-privileges:true --tmpfs /tmp:rw,noexec,nosuid,size=64m "
            f"--entrypoint sh {mounts}{shlex.quote(broker_image)} -c ")
    compile_and = "'mkdir -p /tmp/classes && javac -cp \"/opt/rocketmq/lib/*\" -d /tmp/classes /work/DiscoveryAclProbe.java && java -cp \"/tmp/classes:/opt/rocketmq/lib/*\" DiscoveryAclProbe "
    if "ROAMLY_DISCOVERY_ACL_RESULT PASS" not in quiet(ssh, base + compile_and + "product'"):
        raise RuntimeError("Existing Product publisher account or Broker write path is unavailable")
    if "ROAMLY_DISCOVERY_ACL_RESULT PASS" not in quiet(ssh, base + compile_and + "setup'"):
        raise RuntimeError("Discovery ACL setup did not produce a sanitized pass marker")
    if "ROAMLY_DISCOVERY_ACL_RESULT PASS" not in quiet(ssh, base + compile_and + "verify'"):
        raise RuntimeError("Discovery ACL verification did not produce a sanitized pass marker")
    return env_path, dead_env_path


def open_databases(ssh):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + "/core/.env") as stream:
        values = dict(line.split("=", 1) for line in stream.read().decode().splitlines()
                      if "=" in line and not line.startswith("#"))
    tunnel = forward(ssh, container_network_ip(ssh, "roamly-cloud-mysql-1"), 3306)
    port = tunnel.__enter__()
    databases = {name: pymysql.connect(host="127.0.0.1", port=port, autocommit=True,
        user="roamly_" + name, password=values[name.upper() + "_DB_PASSWORD"],
        database="roamly_" + name) for name in ("merchant", "product", "platform", "discovery")}
    return tunnel, databases


def one(db, sql: str, args=()):
    with db.cursor() as cursor:
        cursor.execute(sql, args)
        return cursor.fetchone()


def wait_until(description: str, supplier, expected, timeout: int = 90):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        last = supplier()
        if expected(last):
            return last
        time.sleep(1)
    raise AssertionError(f"Timed out waiting for {description}; last sanitized state={last!r}")


def outbox_waits_for_retry_after_send_failure(row) -> bool:
    """Recognize the durable retry state after a claimed send fails before Broker confirmation."""
    return row is not None and row[1] == "SENT" and row[2] > 0 \
        and row[4] is None and row[5] is None and row[6] is not None


def envelope(event_id: str, product_id: int, version: int, title: str,
             occurred_at: datetime, trace_id: str) -> tuple[str, str]:
    snapshot = {"productId": product_id, "shopId": product_id + 1, "title": title,
        "subTitle": "增量验收", "productType": "CASH", "priceAmount": 1000,
        "marketAmount": 1200, "totalUseCount": None, "soldCount": version,
        "availableStock": 20, "reviewStatus": "APPROVED", "saleStatus": "ON_SALE",
        "saleBeginTime": (occurred_at - timedelta(days=1)).replace(tzinfo=None).isoformat(),
        "saleEndTime": (occurred_at + timedelta(days=1)).replace(tzinfo=None).isoformat(),
        "aggregateVersion": version, "occurredAt": occurred_at.replace(tzinfo=None).isoformat()}
    event = {"eventId": event_id, "eventType": EVENT_TYPE, "aggregateType": "VoucherProduct",
        "aggregateId": str(product_id), "aggregateVersion": version,
        "occurredAt": occurred_at.astimezone(timezone.utc).isoformat().replace("+00:00", "Z"),
        "traceId": trace_id, "producerService": "roamly-product", "payload": snapshot}
    return json.dumps(snapshot, ensure_ascii=False, separators=(",", ":")), \
        json.dumps(event, ensure_ascii=False, separators=(",", ":"))


def insert_event(product, event_id: str, product_id: int, version: int, title: str,
                 occurred_at: datetime, trace_id: str):
    payload, _ = envelope(event_id, product_id, version, title, occurred_at, trace_id)
    with product.cursor() as cursor:
        cursor.execute("""INSERT INTO event_outbox(event_id,event_type,aggregate_type,aggregate_id,
            aggregate_version,occurred_at,trace_id,producer_service,topic,payload,global_outcome,
            delivery_state,attempts,available_at) VALUES(%s,%s,'VoucherProduct',%s,%s,%s,%s,
            'roamly-product',%s,%s,'COMMITTED','PENDING',0,NOW(6))""",
            (event_id, EVENT_TYPE, str(product_id), version, occurred_at.replace(tzinfo=None),
             trace_id, LOGICAL_TOPIC, payload))


def verify_migrations(product, discovery) -> dict:
    histories = {}
    for name, database, expected in (("product", product, "2"), ("discovery", discovery, "4")):
        with database.cursor() as cursor:
            cursor.execute("SELECT version,success FROM flyway_schema_history ORDER BY installed_rank")
            histories[name] = [(str(v), bool(ok)) for v, ok in cursor.fetchall()]
        if not histories[name] or histories[name][-1] != (expected, True) or not all(ok for _, ok in histories[name]):
            raise AssertionError(name + " Flyway history differs")
    required = {"shop_discovery_projection", "product_discovery_projection",
                "discovery_projection_checkpoint", "event_consumption"}
    with discovery.cursor() as cursor:
        cursor.execute("SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE()")
        if not required <= {row[0] for row in cursor.fetchall()}:
            raise AssertionError("Discovery V2/V3 projection tables are incomplete")
        cursor.execute("""SELECT table_name,column_name FROM information_schema.columns
            WHERE table_schema=DATABASE() AND ((table_name IN
            ('shop_discovery_projection','product_discovery_projection') AND column_name='bootstrap_run_id')
            OR (table_name='discovery_projection_checkpoint' AND column_name IN
            ('run_id','cursor_id','run_state','started_at','completed_at')))""")
        expected = {("shop_discovery_projection", "bootstrap_run_id"),
                    ("product_discovery_projection", "bootstrap_run_id"),
                    *(("discovery_projection_checkpoint", value) for value in
                      ("run_id", "cursor_id", "run_state", "started_at", "completed_at"))}
        if set(cursor.fetchall()) != expected:
            raise AssertionError("Discovery V4 recovery columns differ")
    return histories


def verify_event_flow(ssh, release: str, broker_release: str,
                      cleanup_report: dict | None = None) -> dict:
    """Exercise real public Product writes, then Broker/Inbox/projection boundaries."""
    tunnel, db = open_databases(ssh)
    merchant, product, platform, discovery = (db[name] for name in
                                               ("merchant", "product", "platform", "discovery"))
    run_id = uuid.uuid4().hex
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    phone = "134" + suffix
    shop_id = 8_970_000_000 + int(suffix)
    marker = "发现增量验收-" + run_id
    product_id = failed_product_id = account_id = None
    token = None
    product_owned = account_owned = shop_owned = False
    discovery_event_ids: list[str] = []
    synthetic_event_ids: list[str] = []
    owned_outbox_ids: list[str] = []
    broker_stopped = discovery_stopped = False
    replay_guards = 0
    failed_guard_inserted = False

    def business_event(version: int):
        with product.cursor() as cursor:
            cursor.execute("""SELECT event_id,delivery_state,attempts,occurred_at,
                lease_token,lease_until,available_at FROM event_outbox
                WHERE event_type=%s AND aggregate_type='VoucherProduct' AND aggregate_id=%s
                AND aggregate_version=%s ORDER BY created_at,event_id""",
                (EVENT_TYPE, str(product_id), version))
            rows = cursor.fetchall()
        if len(rows) > 1:
            raise AssertionError(f"Product business command emitted {len(rows)} discovery events for v{version}")
        return rows[0] if rows else None

    def wait_business_event(version: int, state="CONFIRMED", timeout=120):
        row = wait_until(f"business ProductDiscoveryChanged v{version}",
            lambda: business_event(version), lambda value: value is not None and value[1] == state, timeout)
        if row[0] not in discovery_event_ids:
            discovery_event_ids.append(row[0])
        return row

    def update_product(version: int, title: str):
        response = request("PUT", f"/v1/merchant/voucher-products/{product_id}",
                           update_body(version, title=title), token, 200)["data"]
        if response["version"] != version + 1 or response["title"] != title:
            raise AssertionError("Real Product update response version/title differs")
        return response

    try:
        histories = verify_migrations(product, discovery)
        try:
            one(product, "SELECT product_id FROM roamly_discovery.product_discovery_projection LIMIT 1")
            raise AssertionError("Product account unexpectedly reads discovery database")
        except pymysql.MySQLError as error:
            if error.args[0] != 1142:
                raise
        try:
            one(discovery, "SELECT id FROM roamly_product.voucher_product LIMIT 1")
            raise AssertionError("Discovery account unexpectedly reads product database")
        except pymysql.MySQLError as error:
            if error.args[0] != 1142:
                raise

        # Only merchant/shop fixtures are seeded. Product and Outbox facts must come from real HTTP commands.
        account_id, token = register(phone)
        account_owned = True
        with merchant.cursor() as cursor:
            cursor.execute("""INSERT INTO shop(id,name,type_id,city_code,images,address,x,y,sold,comments,
                score,status,source_application_id,business_hours_json,activated_at)
                VALUES(%s,%s,1,'330100','/shop.png','发现验收路',120.1,30.2,0,0,50,
                'ACTIVE',%s,'[]',CURRENT_TIMESTAMP)""", (shop_id, marker, shop_id + 100))
            shop_owned = True
            cursor.execute("""UPDATE merchant_account SET role='TENANT',status='ACTIVE',shop_id=%s,
                disabled_source=NULL,disabled_reason=NULL,disabled_at=NULL,version=version+1
                WHERE id=%s AND phone=%s""", (shop_id, account_id, phone))
            if cursor.rowcount != 1:
                raise AssertionError("Owned merchant account could not be attached to fixture shop")

        created = request("POST", "/v1/merchant/voucher-products",
                          {"productType": "PACKAGE"}, token, 201)["data"]
        product_id = int(created["id"])
        product_owned = True
        if created["shopId"] != str(shop_id) or created["version"] != 0:
            raise AssertionError("Real Product draft ownership/version differs")
        wait_business_event(0)
        update_product(0, marker)
        business = wait_business_event(1)
        wait_until("real Product business Inbox and projection", lambda: one(discovery, """SELECT
            (SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s),
            (SELECT title FROM product_discovery_projection WHERE product_id=%s),
            (SELECT aggregate_version FROM product_discovery_projection WHERE product_id=%s)""",
            (CONSUMER, business[0], product_id, product_id)),
            lambda row: row == (1, marker, 1), 120)

        # Re-publish the real business eventId; the durable Inbox row is the replay guard.
        with product.cursor() as cursor:
            cursor.execute("""UPDATE event_outbox SET delivery_state='PENDING',confirmed_at=NULL,
                lease_token=NULL,lease_until=NULL,available_at=NOW(6) WHERE event_id=%s
                AND delivery_state='CONFIRMED'""", (business[0],))
            if cursor.rowcount != 1:
                raise AssertionError("Exact business duplicate could not be re-queued")
        wait_until("duplicate business event confirmation", lambda: one(product,
            "SELECT delivery_state,attempts FROM event_outbox WHERE event_id=%s", (business[0],)),
            lambda row: row is not None and row[0] == "CONFIRMED" and row[1] >= 2, 120)
        if one(discovery, "SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s",
               (CONSUMER, business[0])) != (1,):
            raise AssertionError("Duplicate business eventId was not deduplicated")

        projected_at = one(discovery, "SELECT occurred_at FROM product_discovery_projection WHERE product_id=%s",
                           (product_id,))[0].replace(tzinfo=timezone.utc)
        # Consumer-only synthetic envelopes test version/time fences; they are never claimed as business facts.
        stale = str(uuid.uuid4()); synthetic_event_ids.append(stale); discovery_event_ids.append(stale)
        insert_event(product, stale, product_id, 0, "旧版本不得覆盖", projected_at + timedelta(minutes=3), run_id)
        older = str(uuid.uuid4()); synthetic_event_ids.append(older); discovery_event_ids.append(older)
        insert_event(product, older, product_id, 1, "同版本旧时间不得覆盖",
                     projected_at - timedelta(microseconds=1), run_id)
        for event_id in (stale, older):
            wait_until("synthetic fence event consumption", lambda value=event_id: one(discovery,
                "SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s",
                (CONSUMER, value)), lambda row: row == (1,), 120)
        if one(discovery, "SELECT title,aggregate_version FROM product_discovery_projection WHERE product_id=%s",
               (product_id,)) != (marker, 1):
            raise AssertionError("Old version/time synthetic event overwrote projection")

        newer = str(uuid.uuid4()); synthetic_event_ids.append(newer); discovery_event_ids.append(newer)
        newer_title = marker + "-same-newer"
        insert_event(product, newer, product_id, 1, newer_title,
                     projected_at + timedelta(microseconds=1), run_id)
        wait_until("same-version newer occurrence", lambda: one(discovery,
            "SELECT title,aggregate_version FROM product_discovery_projection WHERE product_id=%s",
            (product_id,)), lambda row: row == (newer_title, 1), 120)

        # A valid envelope whose effect violates varchar(120) must leave neither Inbox nor projection effect.
        failed_product_id = product_id + 9_000_000
        if one(product, "SELECT COUNT(*) FROM voucher_product WHERE id=%s",
               (failed_product_id,)) != (0,) or one(discovery,
               "SELECT COUNT(*) FROM product_discovery_projection WHERE product_id=%s",
               (failed_product_id,)) != (0,):
            raise AssertionError("Synthetic failure product ID collides with an existing fact")
        failed = str(uuid.uuid4()); synthetic_event_ids.append(failed)
        if one(discovery, "SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s",
               (CONSUMER, failed)) != (0,):
            raise AssertionError("Synthetic failure event ID unexpectedly already exists")
        failure_log_start = datetime.now(timezone.utc).isoformat()
        insert_event(product, failed, failed_product_id, 1, "失" * 121,
                     datetime.now(timezone.utc), run_id)
        wait_until("effect-failure event accepted by Broker", lambda: one(product,
            "SELECT delivery_state FROM event_outbox WHERE event_id=%s", (failed,)),
            lambda row: row == ("CONFIRMED",), 120)
        time.sleep(8)
        if one(discovery, """SELECT
            (SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s),
            (SELECT COUNT(*) FROM product_discovery_projection WHERE product_id=%s)""",
            (CONSUMER, failed, failed_product_id)) != (0, 0):
            raise AssertionError("Inbox/effect local transaction did not roll back together")
        failure_logs = quiet(ssh, "docker logs --since " + shlex.quote(failure_log_start)
                             + " --tail 300 " + CONTAINERS["discovery"] + " 2>&1")
        if "[发现商品投影]" not in failure_logs or "消息处理失败" not in failure_logs:
            raise AssertionError("Effect-failure message was not observed by the real consumer")
        # The rollback has been observed.  Install one exact Inbox tombstone so the
        # intentionally poisonous message cannot keep retrying or create a DLQ fixture.
        with discovery.cursor() as cursor:
            cursor.execute("""INSERT INTO event_consumption
                (consumer_name,event_id,aggregate_type,aggregate_id,aggregate_version)
                VALUES(%s,%s,'VoucherProduct',%s,1)""",
                (CONSUMER, failed, str(failed_product_id)))
        failed_guard_inserted = True
        discovery_event_ids.append(failed)
        if one(discovery, """SELECT
            (SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s),
            (SELECT COUNT(*) FROM product_discovery_projection WHERE product_id=%s)""",
            (CONSUMER, failed, failed_product_id)) != (1, 0):
            raise AssertionError("Poison-message replay guard did not remain effect-free")

        # Restart, consumer outage and Broker outage all use actual Product update commands.
        quiet(ssh, "docker restart " + CONTAINERS["discovery"])
        wait_services(ssh, SERVICES)
        title2 = marker + "-v2"
        update_product(1, title2); event2 = wait_business_event(2)
        wait_until("post-restart business projection", lambda: one(discovery,
            "SELECT title,aggregate_version FROM product_discovery_projection WHERE product_id=%s",
            (product_id,)), lambda row: row == (title2, 2), 120)

        quiet(ssh, "docker stop --time 20 " + CONTAINERS["discovery"])
        discovery_stopped = True
        title3 = marker + "-v3"
        update_product(2, title3); event3 = wait_business_event(3)
        if one(discovery, "SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s",
               (CONSUMER, event3[0])) != (0,):
            raise AssertionError("Stopped discovery unexpectedly consumed business event")
        target(ssh, release, "discovery"); discovery_stopped = False
        wait_services(ssh, SERVICES)
        wait_until("consumer outage business catch-up", lambda: one(discovery,
            "SELECT title,aggregate_version FROM product_discovery_projection WHERE product_id=%s",
            (product_id,)), lambda row: row == (title3, 3), 120)

        broker_command = rocketmq_compose_command(broker_release)
        quiet(ssh, broker_command + " stop rocketmq-broker rocketmq-nameserver")
        broker_stopped = True
        title4 = marker + "-v4"
        updated4 = update_product(3, title4)
        if updated4["version"] != 4:
            raise AssertionError("Broker outage changed Product business commit result")
        event4 = wait_until("business Outbox retry during Broker outage", lambda: business_event(4),
            outbox_waits_for_retry_after_send_failure, 90)
        discovery_event_ids.append(event4[0])
        quiet(ssh, broker_command + " up -d --wait --wait-timeout 180 rocketmq-nameserver rocketmq-broker")
        broker_stopped = False; wait_registered(ssh)
        wait_until("same business event after Broker recovery", lambda: business_event(4),
            lambda row: row is not None and row[0] == event4[0] and row[1] == "CONFIRMED", 180)
        wait_until("business projection after Broker recovery", lambda: one(discovery,
            "SELECT title,aggregate_version FROM product_discovery_projection WHERE product_id=%s",
            (product_id,)), lambda row: row == (title4, 4), 180)

        with product.cursor() as cursor:
            cursor.execute("SELECT event_id,event_type FROM event_outbox WHERE aggregate_type='VoucherProduct' AND aggregate_id=%s",
                           (str(product_id),))
            owned_events = cursor.fetchall()
            owned_outbox_ids = [row[0] for row in owned_events]
            audit_ids = [row[0] for row in owned_events if row[1] == "OperationAuditRecorded"]
        if discovery_event_ids:
            marks = ",".join(["%s"] * len(discovery_event_ids))
            wait_until("all discovery replay guards", lambda: one(discovery,
                f"SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s "
                f"AND event_id IN ({marks})", (CONSUMER, *discovery_event_ids)),
                lambda row: row == (len(set(discovery_event_ids)),), 120)
        if audit_ids:
            marks = ",".join(["%s"] * len(audit_ids))
            wait_until("platform audit replay guards", lambda: one(platform,
                f"SELECT COUNT(*) FROM event_consumption WHERE consumer_name='roamly-platform-audit' "
                f"AND event_id IN ({marks})", tuple(audit_ids)),
                lambda row: row == (len(audit_ids),), 120)
        return {"runId": run_id, "productId": str(product_id),
                "eventIds": list(discovery_event_ids), "syntheticEventIds": synthetic_event_ids,
                "flywayHistory": histories, "fixtureRowsCreated": 3 + len(owned_outbox_ids),
                "replayGuardRowsRetained": len(set(discovery_event_ids)),
                "auditReplayGuardRowsRetained": len(audit_ids),
                "poisonReplayGuardInserted": failed_guard_inserted,
                "transactionBranchVerified": False,
                "checks": [
                    "product/discovery Flyway V2/V4 and V3/V4 structures verified",
                    "service accounts deny cross-database reads with MySQL 1142",
                    "real Gateway Product create/update persisted product and ProductDiscoveryChanged facts",
                    "business Outbox confirmed through Broker and discovery Inbox/projection",
                    "duplicate eventId and aggregateVersion/occurredAt fences verified",
                    "Inbox and projection effect rolled back together on effect failure",
                    "discovery restart and consumer outage recovered actual Product writes",
                    "Broker outage retained the actual Product Outbox event and same eventId recovered",
                    "Seata XID transaction branch intentionally remains unclaimed by this acceptance slice",
                ]}
    finally:
        restore_errors = []
        try:
            if broker_stopped:
                try:
                    quiet(ssh, rocketmq_compose_command(broker_release)
                          + " up -d --wait --wait-timeout 180 rocketmq-nameserver rocketmq-broker")
                    wait_registered(ssh)
                except Exception:
                    restore_errors.append("rocketmq")
            if discovery_stopped:
                try:
                    target(ssh, release, "discovery"); wait_services(ssh, SERVICES)
                except Exception:
                    restore_errors.append("discovery")
            if token:
                try:
                    request("POST", "/v1/merchant/auth/logout", token=token, expected=204)
                except Exception:
                    restore_errors.append("merchant-session")

            if product_id is not None:
                with product.cursor() as cursor:
                    cursor.execute("SELECT event_id FROM event_outbox WHERE aggregate_type='VoucherProduct' AND aggregate_id=%s",
                                   (str(product_id),))
                    owned_outbox_ids = list(dict.fromkeys([*owned_outbox_ids,
                                                          *(row[0] for row in cursor.fetchall()),
                                                          *synthetic_event_ids]))
                if owned_outbox_ids:
                    marks = ",".join(["%s"] * len(owned_outbox_ids))
                    with product.cursor() as cursor:
                        cursor.execute(f"DELETE FROM event_outbox WHERE event_id IN ({marks})", tuple(owned_outbox_ids))
                    with platform.cursor() as cursor:
                        cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-product' "
                                       "AND command_type='AUDIT_APPEND' "
                                       f"AND idempotency_key IN ({marks})", tuple(owned_outbox_ids))
                with platform.cursor() as cursor:
                    cursor.execute("""DELETE FROM operation_audit_log WHERE object_type='VOUCHER_PRODUCT'
                        AND object_id=%s AND action IN
                        ('MERCHANT_VOUCHER_DRAFT_CREATED','MERCHANT_VOUCHER_DRAFT_UPDATED')""",
                        (str(product_id),))
                    cursor.execute("DELETE FROM business_media_voucher_binding_state WHERE product_id=%s",
                                   (product_id,))
                    cursor.execute("""DELETE FROM command_deduplication
                        WHERE caller_service='roamly-product'
                        AND command_type IN ('MEDIA_VOUCHER_PREPARE','MEDIA_VOUCHER_COMMIT','MEDIA_VOUCHER_ROLLBACK')
                        AND JSON_UNQUOTE(JSON_EXTRACT(response_json,'$.productId'))=%s""",
                        (str(product_id),))
                with product.cursor() as cursor:
                    update_keys = tuple(f"voucher-update:{product_id}:{version}" for version in range(4))
                    cursor.execute("""DELETE FROM command_deduplication
                        WHERE caller_service='roamly-product' AND command_type='VoucherProductDraftUpdate'
                        AND idempotency_key IN (%s,%s,%s,%s)""", update_keys)
                    for table in ("voucher_package_item", "voucher_product_detail", "voucher_product_tag",
                                  "voucher_product_cash_rule", "voucher_product_discount_rule",
                                  "voucher_product_multi_use_rule"):
                        cursor.execute(f"DELETE FROM {table} WHERE product_id=%s", (product_id,))
                    if product_owned:
                        cursor.execute("""DELETE FROM voucher_product WHERE id=%s AND shop_id=%s
                            AND (title IS NULL OR title IN (%s,%s,%s,%s))""",
                            (product_id, shop_id, marker, marker + "-v2", marker + "-v3", marker + "-v4"))
            with discovery.cursor() as cursor:
                ids = tuple(value for value in (product_id, failed_product_id) if value is not None)
                if ids:
                    marks = ",".join(["%s"] * len(ids))
                    cursor.execute(f"DELETE FROM product_discovery_projection WHERE product_id IN ({marks})", ids)
                if discovery_event_ids:
                    marks = ",".join(["%s"] * len(discovery_event_ids))
                    cursor.execute(f"SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s "
                                   f"AND event_id IN ({marks})", (CONSUMER, *discovery_event_ids))
                    replay_guards = cursor.fetchone()[0]
                    if replay_guards != len(set(discovery_event_ids)):
                        restore_errors.append("inbox-replay-guards")
            with merchant.cursor() as cursor:
                if account_owned:
                    cursor.execute("DELETE FROM merchant_account WHERE id=%s AND phone=%s",
                                   (account_id, phone))
                if shop_owned:
                    cursor.execute("DELETE FROM shop WHERE id=%s AND name=%s", (shop_id, marker))

            remaining = 0
            if owned_outbox_ids:
                marks = ",".join(["%s"] * len(owned_outbox_ids))
                remaining += one(product, f"SELECT COUNT(*) FROM event_outbox WHERE event_id IN ({marks})",
                                 tuple(owned_outbox_ids))[0]
            if product_id is not None:
                remaining += one(product, "SELECT COUNT(*) FROM voucher_product WHERE id=%s", (product_id,))[0]
                remaining += one(product, "SELECT COUNT(*) FROM event_outbox WHERE aggregate_id=%s",
                                 (str(product_id),))[0]
                remaining += one(platform, "SELECT COUNT(*) FROM operation_audit_log WHERE object_type='VOUCHER_PRODUCT' "
                                 "AND object_id=%s", (str(product_id),))[0]
                remaining += one(platform, "SELECT COUNT(*) FROM business_media_voucher_binding_state WHERE product_id=%s",
                                 (product_id,))[0]
                remaining += one(discovery, "SELECT COUNT(*) FROM product_discovery_projection WHERE product_id=%s",
                                 (product_id,))[0]
                remaining += one(product, """SELECT COUNT(*) FROM command_deduplication
                    WHERE caller_service='roamly-product' AND command_type='VoucherProductDraftUpdate'
                    AND idempotency_key IN (%s,%s,%s,%s)""",
                    tuple(f"voucher-update:{product_id}:{version}" for version in range(4)))[0]
            if failed_product_id is not None:
                remaining += one(discovery, "SELECT COUNT(*) FROM product_discovery_projection WHERE product_id=%s",
                                 (failed_product_id,))[0]
            if account_id is not None:
                remaining += one(merchant, "SELECT COUNT(*) FROM merchant_account WHERE id=%s AND phone=%s",
                                 (account_id, phone))[0]
            remaining += one(merchant, "SELECT COUNT(*) FROM shop WHERE id=%s AND name=%s",
                             (shop_id, marker))[0]
            if cleanup_report is not None:
                cleanup_report.update(cleanupObserved=True, cleanupComplete=not restore_errors and remaining == 0,
                                      restoreErrors=list(restore_errors), ownedRowsRemaining=remaining,
                                      inboxReplayGuardsRetained=replay_guards,
                                      poisonReplayGuardInserted=failed_guard_inserted)
            if remaining:
                restore_errors.append("owned-database-fixtures")
        finally:
            for database in db.values():
                database.close()
            tunnel.__exit__(None, None, None)
        if cleanup_report is not None:
            cleanup_report.update(cleanupComplete=not restore_errors,
                                  restoreErrors=list(restore_errors))
        if restore_errors:
            raise RuntimeError("Acceptance cleanup/restore failed: " + ",".join(restore_errors))


def preflight_runtime(ssh) -> dict:
    """Fail before image creation if Broker health or root storage is unsafe."""
    raw = quiet(ssh, "df -Pk / | awk 'NR==2 {gsub(/%/,\"\",$5); print $5\"|\"$4}'")
    values = raw.split("|", 1)
    if len(values) != 2 or not all(value.isdigit() for value in values):
        raise RuntimeError("Root filesystem preflight returned an invalid shape")
    used_percent, available_kib = map(int, values)
    # RocketMQ rejects writes at its configured 75% disk ratio. Keep root below
    # that authoritative threshold and retain the absolute free-space floor.
    if used_percent >= 75 or available_kib < 15 * 1024 * 1024:
        raise RuntimeError("Root filesystem is too full for a safe immutable-image rollout")
    broker = container_state(ssh, "roamly-cloud-rocketmq-broker-1")
    if broker["health"] != "healthy":
        raise RuntimeError("RocketMQ Broker is not healthy before deployment")
    return {"rootUsedPercent": used_percent,
            "rootAvailableKiB": available_kib, "brokerHealthy": True}


def postbuild_runtime_gate(ssh, sha: str, release: str, previous: dict, current: dict,
                           preflight: dict, verification_tool_sha: str | None = None,
                           build_resume: dict | None = None) -> dict:
    """Recheck after both immutable builds, before ACL/config or application changes."""
    try:
        return preflight_runtime(ssh)
    except Exception as original:
        failed = []
        # Normally both old images are still running; avoid needless recreation.
        for name in SERVICES:
            try:
                if current[name] is None:
                    if name != "discovery" or discovery_exists(ssh):
                        raise RuntimeError("Unexpected service appeared before first deployment")
                    continue
                state = container_state(ssh, CONTAINERS[name])
                if state["image"] != current[name]["imageId"] or state["health"] != "healthy":
                    target(ssh, previous[name], name)
                    state = container_state(ssh, CONTAINERS[name])
                    if state["image"] != current[name]["imageId"] or state["health"] != "healthy":
                        raise RuntimeError("Previous application image did not recover")
            except Exception:
                failed.append(name)
        attempt = {"gitSha": sha, "runtimeGitSha": sha,
            "verificationToolGitSha": verification_tool_sha or sha, "release": release,
            "verifiedAt": datetime.now(timezone.utc).isoformat(), "allPassed": False,
            "failureStage": "POST_BUILD_RUNTIME_PREFLIGHT", "failureType": type(original).__name__,
            "firstError": str(original)[:500], "previousReleasesRestored": not failed,
            "restoreFailures": failed, "diskPreflight": preflight,
            "applicationUpdateStarted": False, "aclUpdateStarted": False,
            "discoveryDeployment": {"firstDeployment": current.get("discovery") is None,
                                    "previousAbsent": current.get("discovery") is None},
            "cleanup": {"cleanupObserved": True, "cleanupComplete": True,
                        "ownedRowsRemaining": 0, "fixturesCreated": 0},
            "cacheImagesOrVolumesRemoved": False, "credentialsExposed": False}
        if build_resume is not None:
            attempt["buildResume"] = build_resume
        attempt_name = ("discovery-product-events-attempt-"
            + datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ") + ".json")
        (ROOT / "docs/verification" / attempt_name).write_text(
            json.dumps(attempt, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        if hasattr(original, "add_note"):
            original.add_note("Post-build runtime gate failed; previous images retained/recovered; no automatic cleanup")
        raise


def verify_docs_and_isolation(ssh, images: dict[str, str], untouched: dict) -> dict:
    documents = {name: actual_service_openapi(ssh, name) for name in SERVICES}
    for document in documents.values():
        verify_refs(document)
    if "/v1/shops/discovery" not in documents["discovery"].get("paths", {}):
        raise AssertionError("Discovery OpenAPI route missing")
    for name in SERVICES:
        with forward(ssh, container_network_ip(ssh, CONTAINERS[name]), 8080) as port:
            with urllib.request.urlopen(f"http://127.0.0.1:{port}/doc.html", timeout=20) as response:
                if response.status != 200:
                    raise AssertionError(name + " Knife4j unavailable")
        state = container_state(ssh, CONTAINERS[name])
        if state["image"] != images[name] or not state["readOnlyRoot"] \
                or state["portBindings"] or state["health"] != "healthy":
            raise AssertionError(name + " image/root/port isolation differs")
        logs = quiet(ssh, f"docker logs --since 45m --tail 1800 {CONTAINERS[name]} 2>&1")
        if re.search(r"\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)", logs):
            raise AssertionError(name + " bounded log security check failed")
    require_gateway_only(quiet(ssh, "docker ps --format '{{.Names}}|{{.Ports}}'"))
    try:
        response = urllib.request.urlopen(
            f"http://{HOST}:18080/api/internal/v1/discovery/bootstrap/products?afterId=0&limit=1",
            timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        response.read()
        if response.status != 404:
            raise AssertionError("Gateway exposed an internal product route")
    try:
        response = urllib.request.urlopen(
            f"http://{HOST}:18080/api/v1/shops/discovery", timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        response.read()
        if response.status != 400:
            raise AssertionError("Gateway discovery route did not reach validation")
    current_untouched = application_snapshot(ssh)
    if current_untouched != untouched:
        raise AssertionError("Unrelated application/infra container changed")
    return documents


def container_state(ssh, container: str) -> dict:
    """Read only non-sensitive container fields; never return Config/Env or a full inspect."""
    template = ('{{.Image}}|{{.HostConfig.ReadonlyRootfs}}|'
        '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}|'
        '{{json .HostConfig.PortBindings}}|'
        '{{json (index .Config.Labels "com.docker.compose.project")}}|'
        '{{json (index .Config.Labels "com.docker.compose.service")}}')
    values = quiet(ssh, "docker inspect --format " + shlex.quote(template)
                   + " " + shlex.quote(container)).split("|", 5)
    if len(values) != 6:
        raise AssertionError("Bounded container inspection returned an invalid shape")
    return {"image": values[0], "readOnlyRoot": values[1].lower() == "true",
            "health": values[2], "portBindings": json.loads(values[3]),
            "composeProject": json.loads(values[4]), "composeService": json.loads(values[5])}


def published_bindings(output: str) -> list[dict]:
    """Parse every Docker published binding, including IPv4, IPv6 and localhost forms."""
    result = []
    for line in output.splitlines():
        if "|" not in line:
            continue
        container, ports = line.split("|", 1)
        for value in ports.split(","):
            value = value.strip()
            if "->" not in value:
                continue
            host, target = value.split("->", 1)
            host_port = host.rsplit(":", 1)[-1]
            if not host_port.isdigit():
                raise AssertionError("Docker published-port format is not understood")
            result.append({"container": container, "hostPort": int(host_port),
                           "target": target})
    return result


def require_gateway_only(output: str) -> list[dict]:
    bindings = published_bindings(output)
    if not bindings or {item["container"] for item in bindings} != {"roamly-cloud-gateway-1"} \
            or {item["hostPort"] for item in bindings} != {18080}:
        raise AssertionError("Only Gateway with the exact host-port set {18080} may be published")
    return bindings


def application_snapshot(ssh) -> dict:
    lines = quiet(ssh, "docker ps -a --filter name=roamly-cloud- --format '{{.Names}}|{{.ID}}|{{.Image}}'")
    return {parts[0]: {"containerId": parts[1], "image": parts[2]}
            for line in lines.splitlines() if len(parts := line.split("|")) == 3
            and parts[0] not in CONTAINERS.values()}


def finance_runtime_guard(ssh, pointer: dict) -> dict:
    """Prove the unrelated Finance runtime and forward-only V9 schema are unchanged."""
    expected_image = pointer.get("imageId")
    if pointer.get("databaseMigration") != "V9" \
            or not re.fullmatch(r"sha256:[a-f0-9]{64}", expected_image or ""):
        raise RuntimeError("Finance verified pointer is not an exact V9 runtime")
    state = container_state(ssh, "roamly-cloud-finance-1")
    if state["image"] != expected_image or state["health"] != "healthy" \
            or state["portBindings"]:
        raise RuntimeError("Finance runtime differs from its verified V9 pointer")
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + "/core/.env") as stream:
        values = dict(line.split("=", 1) for line in stream.read().decode().splitlines()
                      if "=" in line and not line.startswith("#"))
    tunnel = forward(ssh, container_network_ip(ssh, "roamly-cloud-mysql-1"), 3306)
    port = tunnel.__enter__()
    database = None
    try:
        database = pymysql.connect(host="127.0.0.1", port=port, autocommit=True,
            user="roamly_finance", password=values["FINANCE_DB_PASSWORD"],
            database="roamly_finance")
        with database.cursor() as cursor:
            cursor.execute("SELECT version,success FROM flyway_schema_history ORDER BY installed_rank")
            history = [(str(version), bool(success)) for version, success in cursor.fetchall()]
    finally:
        if database is not None:
            database.close()
        tunnel.__exit__(None, None, None)
    if history != [(str(version), True) for version in range(1, 10)]:
        raise RuntimeError("Finance Flyway history is not the exact successful V1 through V9 chain")
    return {"imageId": expected_image, "databaseMigration": "V9",
            "flywayVersions": [version for version, _ in history], "healthy": True}


def publish_verified_pointers(ssh, values: dict[str, dict]):
    """Atomically replace each pointer and restore every prior value on partial failure."""
    if set(values) != set(SERVICES):
        raise RuntimeError("Verified pointer publication requires both application services")
    token = secrets.token_hex(8)
    with ssh.open_sftp() as sftp:
        originals, staged, published = {}, {}, []
        try:
            for name in SERVICES:
                target_path = f"{REMOTE_ROOT}/{name}-verified.json"
                try:
                    with sftp.open(target_path) as stream:
                        originals[name] = stream.read()
                except FileNotFoundError:
                    originals[name] = None
                staged[name] = target_path + ".tmp-" + token
                payload = json.dumps(values[name], ensure_ascii=False, indent=2).encode() + b"\n"
                with sftp.open(staged[name], "wx") as stream:
                    sftp.chmod(staged[name], 0o600)
                    stream.write(payload)
                    stream.flush()
            for name in SERVICES:
                sftp.posix_rename(staged[name], f"{REMOTE_ROOT}/{name}-verified.json")
                published.append(name)
        except Exception as original:
            recovery_errors = []
            for name in reversed(published):
                target_path = f"{REMOTE_ROOT}/{name}-verified.json"
                try:
                    if originals[name] is None:
                        sftp.remove(target_path)
                    else:
                        restore_path = target_path + ".restore-" + token
                        with sftp.open(restore_path, "wx") as stream:
                            sftp.chmod(restore_path, 0o600)
                            stream.write(originals[name])
                            stream.flush()
                        sftp.posix_rename(restore_path, target_path)
                except Exception:
                    recovery_errors.append(name)
            for path in staged.values():
                with contextlib.suppress(Exception):
                    sftp.remove(path)
            if recovery_errors:
                raise RuntimeError("Verified pointer publication and recovery failed for: "
                                   + ",".join(recovery_errors)) from original
            raise RuntimeError("Verified pointer publication failed; prior pointers restored") from original


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--confirm-target", required=True,
                        help="Must exactly match the authorized VM address")
    parser.add_argument("--resume-built", metavar="RUNTIME_SHA",
                        help="Resume exact prepared images only after all committed-source/artifact gates pass")
    args = parser.parse_args(argv)
    if args.confirm_target != HOST:
        parser.error("--confirm-target must exactly match the authorized VM")
    if args.resume_built is not None and not re.fullmatch(r"[a-f0-9]{40}", args.resume_built):
        parser.error("--resume-built requires an exact lowercase 40-character Git revision")
    return args


def main(argv=None):
    args = parse_args(argv)
    tool_sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if not re.fullmatch(r"[a-f0-9]{40}", tool_sha):
        raise SystemExit("Invalid Git revision")
    sha = args.resume_built or tool_sha
    dirty = subprocess.check_output(["git", "status", "--porcelain", "--", *SOURCES],
                                    cwd=ROOT, text=True).strip()
    if dirty:
        raise SystemExit("Commit Product/Discovery sources and this acceptance tooling first")
    resume_attempt = None
    if args.resume_built is not None:
        validate_resume_revision(sha, tool_sha)
        resume_attempt = find_resume_attempt(sha)
    else:
        maven = shutil.which("mvn.cmd") or shutil.which("mvn")
        if not maven:
            raise SystemExit("Maven executable not found")
        subprocess.run([maven, "--no-transfer-progress", "-pl", "roamly-product,roamly-discovery",
                        "-am", "clean", "package", "-DskipTests"], cwd=ROOT, check=True)
    verify_application_artifacts()
    subprocess.run(["javac", "--release", "21", "-d", str(ROOT / ".runtime"),
                    str(ROOT / "deploy/Healthcheck.java")], check=True)

    with connect() as ssh:
        preflight = preflight_runtime(ssh)
        with ssh.open_sftp() as sftp:
            current = {}
            for name in SERVICES:
                try:
                    with sftp.open(f"{REMOTE_ROOT}/{name}-verified.json") as stream:
                        current[name] = json.loads(stream.read())
                except FileNotFoundError:
                    if name != "discovery":
                        raise
                    current[name] = None
            gateway = json.loads(sftp.open(REMOTE_ROOT + "/gateway-verified.json").read())
            broker = json.loads(sftp.open(REMOTE_ROOT + "/rocketmq-verified.json").read())
            finance_pointer = json.loads(sftp.open(REMOTE_ROOT + "/finance-verified.json").read())
            previous = {name: current[name]["release"] if current[name] else None for name in SERVICES}
            compose = yaml.safe_load(sftp.open(previous["product"] + "/compose.yaml").read())
        first_deployment = classify_first_deployment(current["discovery"] is not None, discovery_exists(ssh))
        if compose.get("name") != "roamly-cloud" or "product" not in compose.get("services", {}):
            raise RuntimeError("Product baseline must use the existing roamly-cloud Compose project")
        previous_product_document = actual_service_openapi(ssh, "product")
        for name, path in previous.items():
            if name == "discovery" and first_deployment and path is None:
                continue
            if not re.fullmatch(re.escape(REMOTE_ROOT) + r"/releases/[a-f0-9]{40}/[^\s]+", path):
                raise RuntimeError(name + " previous release path is unsafe")
        untouched = application_snapshot(ssh)
        release = f"{REMOTE_ROOT}/releases/{sha}/discovery-product-events"
        base = gateway["baseImage"]
        if not re.fullmatch(r"[a-z0-9./:_-]+@sha256:[a-f0-9]{64}", base):
            raise RuntimeError("Invalid immutable Java runtime image")
        finance_before = finance_runtime_guard(ssh, finance_pointer)
        build_resume = {"requested": resume_attempt is not None, "verified": False}
        if resume_attempt is not None:
            images, proof = verify_built_release(
                ssh, sha, release, resume_attempt, base, gateway["imageId"])
            build_resume.update(proof)
        else:
            with ssh.open_sftp() as sftp:
                for directory in (f"{REMOTE_ROOT}/releases/{sha}", release,
                                  *(release + "/" + name for name in SERVICES)):
                    try:
                        sftp.mkdir(directory, mode=0o700)
                    except IOError:
                        sftp.stat(directory)
                for name in SERVICES:
                    directory = release + "/" + name
                    sftp.put(str(JARS[name]), directory + "/application.jar")
                    sftp.put(str(ROOT / "deploy/Dockerfile.runtime"), directory + "/Dockerfile")
                    sftp.put(str(ROOT / ".runtime/Healthcheck.class"), directory + "/Healthcheck.class")
            images = {}
            for name in SERVICES:
                quiet(ssh, f"cd {release}/{name} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} "
                      f"--label org.opencontainers.image.revision={sha} -t roamly-{name}:{sha} .", 900)
                images[name] = quiet(ssh, f"docker image inspect roamly-{name}:{sha} --format '{{{{.Id}}}}'")
                if not re.fullmatch(r"sha256:[a-f0-9]{64}", images[name]):
                    raise RuntimeError(name + " immutable image ID invalid")
        postbuild = postbuild_runtime_gate(ssh, sha, release, previous, current, preflight,
                                            tool_sha, build_resume)
        broker_image = broker["imageId"]
        acl_env, dead_letter_env = ensure_discovery_acl(ssh, release, broker_image)
        compose["services"]["product"]["image"] = images["product"]
        compose["services"]["product"]["pull_policy"] = "never"
        # Product uses its already verified Pub-only account; no new write credential is introduced.
        append_env(compose["services"]["product"], SECURITY + "/product-audit.env")
        compose["services"]["discovery"] = discovery_service(
            images["discovery"], acl_env, dead_letter_env)
        with ssh.open_sftp() as sftp, sftp.open(release + "/compose.yaml", "w") as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))
        command = f"cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env"
        result = documents = None
        restored = False
        cleanup_report = {"cleanupObserved": False, "cleanupComplete": False,
                          "restoreErrors": []}
        evidence = evidence_skeleton(sha, release, previous)
        evidence.update(runtimeGitSha=sha, verificationToolGitSha=tool_sha, buildResume=build_resume)
        evidence["discoveryDeployment"].update(firstDeployment=first_deployment,
                                                previousAbsent=first_deployment)
        discovery_creation_attempted = False
        rollback_result = {}
        try:
            quiet(ssh, command + " config --quiet")
            discovery_creation_attempted = first_deployment
            quiet(ssh, command + " up -d --no-deps --wait --wait-timeout 240 product discovery", 300)
            wait_services(ssh, SERVICES)
            # Repeat ACL denial checks after the real application has joined its consumer group.
            ensure_discovery_acl(ssh, release, broker_image)
            result = verify_event_flow(ssh, release, broker["release"], cleanup_report)
            documents = verify_docs_and_isolation(ssh, images, untouched)

            # Product old SHA rollback is real; first Discovery deployment returns
            # to absent, never to a fabricated old release. Databases stay forward-only.
            rollback_result = restore_previous_state(ssh, previous, current, images,
                first_deployment, discovery_creation_attempted)
            old_product_document = actual_service_openapi(ssh, "product")
            if any(old_product_document.get(key) != previous_product_document.get(key)
                   for key in ("paths", "components")):
                raise AssertionError("Product old SHA rollback contract differs from its verified baseline")
            rollback_result["productOldContractVerified"] = True
            for name in SERVICES:
                target(ssh, release, name)
            wait_services(ssh, SERVICES)
            restored = True
            restored_documents = verify_docs_and_isolation(ssh, images, untouched)
            if restored_documents != documents:
                raise AssertionError("Current OpenAPI was not restored byte-for-byte")
            finance_after = finance_runtime_guard(ssh, finance_pointer)
            if finance_after != finance_before:
                raise AssertionError("Finance V9 runtime or Flyway history changed during deployment")
        except Exception as original:
            try:
                restore_previous_state(ssh, previous, current, images,
                    first_deployment, discovery_creation_attempted)
                failed = []
            except Exception as recovery_error:
                failed = list(getattr(recovery_error, "restoreFailures", ("previous-state",)))
            attempt = {
                "gitSha": sha,
                "runtimeGitSha": sha,
                "verificationToolGitSha": tool_sha,
                "buildResume": build_resume,
                "verifiedAt": datetime.now(timezone.utc).isoformat(),
                "allPassed": False,
                "failureType": type(original).__name__,
                "previousReleasesRestored": not failed,
                "restoreFailures": failed,
                "cleanup": cleanup_report,
                "diskPreflight": preflight,
                "diskPostBuild": postbuild,
                "discoveryDeployment": evidence["discoveryDeployment"],
                "volumesRemoved": False,
                "credentialsExposed": False,
            }
            attempt_name = ("discovery-product-events-attempt-"
                            + datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ") + ".json")
            (ROOT / "docs/verification" / attempt_name).write_text(
                json.dumps(attempt, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            if failed:
                raise RuntimeError("Acceptance failed and previous releases could not be restored: "
                                   + ",".join(failed)) from original
            raise

        now = datetime.now(timezone.utc).isoformat()
        evidence["verifiedAt"] = now
        evidence["imageIds"] = images
        evidence["migrations"]["v3V4StructureVerified"] = True
        evidence["migrations"]["flywayHistory"] = result["flywayHistory"]
        evidence["acl"].update(subscribeAllowed=True, publishDenied=True, crossTopicDenied=True,
                               crossGroupDenied=True, administrationDenied=True)
        evidence["transport"].update(brokerAccepted=True, outboxConfirmed=True,
                                     inboxConsumed=True, projectionApplied=True,
                                     localBusinessWriteVerified=True,
                                     fullTransactionBranchVerified=False)
        evidence["idempotency"].update(duplicateEventIdDeduplicated=True,
                                       staleAggregateVersionRejected=True,
                                       sameVersionOlderOccurredAtRejected=True,
                                       sameVersionNewerOccurredAtApplied=True,
                                       inboxEffectFailureRolledBack=True)
        evidence["recovery"].update(consumerRestartVerified=True,
                                    consumerOutageCatchupVerified=True,
                                    brokerOutageOutboxRetentionVerified=True,
                                    brokerRecoveryVerified=True)
        evidence["documentation"].update(productOpenApi=True, discoveryOpenApi=True,
                                         productKnife4j=True, discoveryKnife4j=True,
                                         gatewayInternalDenied=True)
        evidence["isolation"].update(onlyGatewayPublished=True, readOnlyRoots=True,
                                     unrelatedContainersUnchanged=True,
                                     diskPreflight=preflight, diskPostBuild=postbuild,
                                     financeV9Unchanged=True, financeGuard=finance_after)
        evidence["rollback"].update(**rollback_result, currentShaRestored=restored)
        evidence["cleanup"]["ownedBusinessRowsRemaining"] = 0
        evidence["cleanup"]["outboxRowsRemaining"] = 0
        evidence["cleanup"]["inboxReplayGuardsRetained"] = result["replayGuardRowsRetained"]
        evidence["cleanup"]["auditInboxReplayGuardsRetained"] = result["auditReplayGuardRowsRetained"]
        evidence["cleanup"]["poisonReplayGuardInserted"] = result["poisonReplayGuardInserted"]
        evidence["checks"] = [*result["checks"],
            "dedicated discovery ACL permits only Topic+Group subscription and denies write/admin/cross-scope",
            "actual product/discovery OpenAPI references and Knife4j verified",
            "Gateway internal path denied, read-only roots and only Gateway 18080 published",
            ("verified old product image/contract restored; first-deploy Discovery returned to absent; current SHA restored"
             if first_deployment else "previous verified images healthy on forward schema; current SHA restored without volume changes"),
            "exact owned business/outbox/projection fixtures cleaned; Inbox replay guards retained"]
        evidence["allPassed"] = True

        # Persist current-service pointers only after restoration and successful exact cleanup.
        pointer_values = {}
        for name in SERVICES:
            updated = {**(current[name] or {}), "gitSha": sha, "imageId": images[name],
                       "runtimeGitSha": sha, "verificationToolGitSha": tool_sha,
                       "release": release, "verifiedAt": now,
                       "baseImage": base,
                       "latestVerificationEvidence": "docs/verification/discovery-product-events.json",
                       "deployedOpenApiVerified": True, "rollbackVerified": True}
            if name == "product":
                updated.update(productLocalDiscoveryOutboxImplemented=True,
                               productLocalDiscoveryOutboxVerified=True,
                               productDiscoveryTransactionBranchVerified=False)
            else:
                updated.pop("rollbackVerified", None)
                updated.update(productDiscoveryConsumerImplemented=True,
                               productDiscoveryConsumerVerified=True,
                               productDiscoveryInboxDedupVerified=True,
                               firstDeployment=first_deployment,
                               previousAbsent=first_deployment,
                               previousStateRollbackVerified=True,
                               oldShaRollbackVerified=not first_deployment,
                               flywayVersions=["1", "2", "3", "4"],
                               databaseMigration="V4")
            pointer_values[name] = updated
        publish_verified_pointers(ssh, pointer_values)
        EVIDENCE_PATH.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n",
                                 encoding="utf-8")
        for name, document in documents.items():
            (ROOT / f"docs/openapi/{name}-deployed.json").write_text(
                json.dumps(document, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"gitSha": sha, "runtimeGitSha": sha,
                          "verificationToolGitSha": tool_sha, "checks": len(evidence["checks"]),
                          "allPassed": True, "fixturesRemaining": 0}, indent=2))


if __name__ == "__main__":
    main()
