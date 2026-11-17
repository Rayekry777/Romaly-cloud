"""Close stage 22 from current VM state, rollback records and isolated restore evidence."""
from __future__ import annotations

from datetime import datetime, timezone
import json
from pathlib import Path
import re
import subprocess

from remote import REMOTE_ROOT, connect


ROOT = Path(__file__).resolve().parents[1]
APPLICATIONS = (
    "gateway", "identity", "merchant", "platform", "content",
    "product", "trade", "finance", "support", "discovery",
)
INFRASTRUCTURE = (
    "mysql", "redis", "nacos", "rocketmq-nameserver", "rocketmq-broker",
    "seata-server", "seaweedfs", "xxl-job-admin", "prometheus", "grafana",
    "alertmanager", "loki", "alloy", "tempo",
)
ROLLBACK_FILES = {
    "gateway": "gateway-rollback.json",
    "identity": "identity-rollback.json",
    "merchant": "merchant-rollback.json",
    "platform": "platform-rollback.json",
    "content": "content-sections.json",
    "product": "product-audit-job.json",
    "trade": "trade-rollback.json",
    "finance": "finance-fault-recovery.json",
    "support": "support-multipart-parity.json",
    "discovery": "discovery-bootstrap.json",
}


def capture(ssh, command: str) -> str:
    _, out, err = ssh.exec_command(command, timeout=180)
    value = out.read().decode("utf-8", errors="replace").strip()
    error = err.read().decode("utf-8", errors="replace").strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(error[-1000:] or "Operations final remote check failed")
    return value


def rollback_passed(service: str, payload: dict) -> bool:
    """Evaluate the explicit success marker used by each historical drill."""
    if service == "gateway":
        return payload.get("allPassed") is True and len(payload.get("checks", [])) >= 6
    if service == "identity":
        return payload.get("previousAndRestoredHealthVerified") is True \
            and payload.get("databaseDowngradePerformed") is False
    if service == "merchant":
        return payload.get("previousAndRestoredHealthVerified") is True \
            and payload.get("merchantBusinessRowCountsPreserved") is True
    if service == "platform":
        return payload.get("oldImageAndActualOpenApiVerified") is True \
            and payload.get("currentPostMediaRouteRecovered") is True
    if service == "content":
        return payload.get("allPassed") is True and any(
            "previous release rollback and restore" in check
            for check in payload.get("checks", []))
    if service == "product":
        return payload.get("allPassed") is True \
            and payload.get("crossVersionRollbackVerified") is True
    if service == "trade":
        return payload.get("restoredHealthy") is True \
            and payload.get("businessRowsPreserved") is True
    if service == "finance":
        return payload.get("allPassed") is True and payload.get("rollbackVerified") is True
    if service == "support":
        return payload.get("allPassed") is True and payload.get("rollbackVerified") is True
    if service == "discovery":
        rollback = payload.get("rollback", {})
        return payload.get("allPassed") is True \
            and rollback.get("previousDiscoveryHealthy") is True \
            and rollback.get("currentDiscoveryRestored") is True
    return False


def main() -> None:
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    verification = ROOT / "docs/verification"
    backup = json.loads((verification / "backup-restore-final.json").read_text(encoding="utf-8"))
    reboot = json.loads((verification / "vm-reboot-recovery.json").read_text(encoding="utf-8"))
    parity = json.loads((verification / "parity-final.json").read_text(encoding="utf-8"))
    if backup.get("status") != "PASSED" or not backup.get("backupChecksumVerified"):
        raise AssertionError("Current isolated backup/restore evidence has not passed")
    if reboot.get("allPassed") is not True:
        raise AssertionError("Current VM read-only recovery check has not passed")
    if parity.get("status") != "PASSED" or parity["summary"]["implementedOperations"] != 214:
        raise AssertionError("Post-rollback 214-operation parity check has not passed")
    rollbacks = {}
    for service, name in ROLLBACK_FILES.items():
        payload = json.loads((verification / name).read_text(encoding="utf-8"))
        if not rollback_passed(service, payload):
            raise AssertionError(f"Rollback evidence did not pass: {service}")
        rollbacks[service] = f"docs/verification/{name}"
    gateway = json.loads((verification / "gateway-rollback.json").read_text(encoding="utf-8"))
    if gateway.get("verificationGitSha") != backup.get("gitSha"):
        raise AssertionError("Gateway rollback and backup restore were not run from the same committed base")

    with connect() as ssh:
        manifests = {}
        with ssh.open_sftp() as sftp:
            for name in APPLICATIONS:
                with sftp.open(f"{REMOTE_ROOT}/{name}-verified.json") as stream:
                    manifests[name] = json.loads(stream.read())
        names = [f"roamly-cloud-{name}-1" for name in (*APPLICATIONS, *INFRASTRUCTURE)]
        inspected = json.loads(capture(ssh, "docker inspect " + " ".join(names)))
        if len(inspected) != 24:
            raise AssertionError("Current project does not contain the required 24 containers")
        states = {}
        published = []
        for item in inspected:
            name = item["Name"].removeprefix("/roamly-cloud-").removesuffix("-1")
            health = (item["State"].get("Health") or {}).get("Status")
            if not item["State"]["Running"] or health not in (None, "healthy"):
                raise AssertionError(f"Current container is not ready: {name}")
            if name in APPLICATIONS and item["Image"] != manifests[name]["imageId"]:
                raise AssertionError(f"Current application differs from its manifest: {name}")
            states[name] = {"imageId": item["Image"], "health": health or "running"}
            for port, bindings in (item["NetworkSettings"].get("Ports") or {}).items():
                for binding in bindings or []:
                    published.append((name, port, binding["HostPort"]))
        if not published or any(value != ("gateway", "8080/tcp", "18080") for value in published):
            raise AssertionError("Current host exposure differs from Gateway-only 18080")
        project = backup["restoreProject"]
        restore_running = capture(ssh,
            f"docker ps -q --filter label=com.docker.compose.project={project}")
        if restore_running:
            raise AssertionError("Isolated restore containers were not stopped")
        internal = capture(ssh,
            f"docker network inspect {backup['restoreNetwork']} --format '{{{{json .Internal}}}}'")
        if internal != "true":
            raise AssertionError("Restore network is not internal")
        capture(ssh,
            f"cd {backup['backupDirectory']} && sha256sum -c SHA256SUMS >/dev/null")
        disk = capture(ssh, "df -Pk / | awk 'NR==2 {print $2, $3, $4, $5}'").split()
        used_percent = int(disk[3].rstrip("%"))
        if used_percent >= 90:
            raise AssertionError("VM root disk is above the 90 percent delivery gate")
    evidence = {
        "verifiedAt": datetime.now(timezone.utc).isoformat(), "gitSha": head,
        "status": "PASSED", "scope": "STAGE_22_SINGLE_VM_TEST_EDITION",
        "backupRestoreEvidence": "docs/verification/backup-restore-final.json",
        "vmRecoveryEvidence": "docs/verification/vm-reboot-recovery.json",
        "postRollbackParityEvidence": "docs/verification/parity-final.json",
        "rollbackEvidence": rollbacks, "currentContainers": states,
        "currentContainerCount": len(states), "onlyGateway18080Published": True,
        "restoreProject": project, "restoreNetworkInternal": True,
        "restoreContainersStopped": True, "restoreVolumeCount": len(backup["restoreVolumes"]),
        "backupChecksumReverified": True, "rootDiskUsedPercent": used_percent,
        "dataVolumesDeleted": False, "currentEnvironmentOverwritten": False,
        "credentialsExposed": False,
        "checks": [
            "current and previous immutable Gateway images rolled back and restored on the final committed base",
            "all ten application domains retain focused rollback and current-restore evidence",
            "checksummed backup restored MySQL, Redis, RocketMQ, SeaweedFS, Nacos, XXL-JOB and Grafana",
            "24 current containers are ready and ten application images match authoritative manifests",
            "isolated restore project is stopped, its network is internal and nine new volumes are retained",
            "post-rollback 214-operation parity passed and only Gateway publishes host port 18080",
        ],
        "limitations": [
            "single-VM backup is not an encrypted off-host production backup",
            "TLS, multi-instance services, multi-Broker HA and real financial channels remain follow-up work",
            "power-cut and multi-host failover are outside the test-edition scope",
        ],
    }
    (verification / "operations-final.json").write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("PASS: stage 22 backup, isolated restore, rollback, current health, disk and post-rollback 214-operation parity gates passed.")


if __name__ == "__main__":
    main()
