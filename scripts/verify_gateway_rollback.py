"""Rollback the verified Gateway image once, restore it, and record bounded evidence."""
from __future__ import annotations

from datetime import datetime, timezone
import json
from pathlib import Path
import re
import subprocess

from deploy_gateway import CORE_ENV, compose_command, request, validate_only_gateway_port
from remote import REMOTE_ROOT, connect, execute


ROOT = Path(__file__).resolve().parents[1]
CONTAINER = "roamly-cloud-gateway-1"


def validate_release(value: dict) -> None:
    sha = value.get("gitSha")
    image = value.get("imageId")
    release = value.get("release")
    if not isinstance(sha, str) or not re.fullmatch(r"[a-f0-9]{40}", sha):
        raise RuntimeError("Gateway rollback SHA is invalid")
    if not isinstance(image, str) or not re.fullmatch(r"sha256:[a-f0-9]{64}", image):
        raise RuntimeError("Gateway rollback image ID is invalid")
    expected = REMOTE_ROOT + "/releases/" + sha + "/gateway"
    if release != expected:
        raise RuntimeError("Gateway rollback release path is not bound to its SHA")


def capture(ssh, command: str) -> str:
    _, out, err = ssh.exec_command(command, timeout=120)
    value = out.read().decode().strip()
    error = err.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(error[-1200:] or "Gateway rollback check failed")
    return value


def deploy(ssh, value: dict) -> None:
    validate_release(value)
    release = value["release"]
    with ssh.open_sftp() as sftp:
        sftp.stat(release + "/compose.yaml")
    if execute(ssh, compose_command(release, "config --quiet")):
        raise RuntimeError("Gateway rollback Compose is invalid")
    if execute(ssh, compose_command(
            release, "up -d --no-deps --wait --wait-timeout 180 gateway")):
        raise RuntimeError("Gateway rollback target did not become healthy")
    revision = capture(ssh, "docker inspect " + CONTAINER
                       + " --format '{{index .Config.Labels \"org.opencontainers.image.revision\"}}'")
    image = capture(ssh, "docker inspect " + CONTAINER + " --format '{{.Image}}'")
    if revision != value["gitSha"] or image != value["imageId"]:
        raise RuntimeError("Gateway container does not match the selected immutable target")


def verify_public_surface(ssh) -> None:
    request("GET", "/api/v1/cities", 200)
    body, _ = request("GET", "/v3/api-docs", 200)
    if not json.loads(body).get("openapi"):
        raise RuntimeError("Gateway OpenAPI was not restored")
    request("GET", "/doc.html", 200)
    request("GET", "/internal/v1/users", 404)
    ports = capture(ssh, "docker ps --filter label=com.docker.compose.project=roamly-cloud "
                    "--format '{{.Names}}|{{.Ports}}' | grep -E '0.0.0.0|\\[::\\]' || true")
    validate_only_gateway_port(ports)


def main() -> None:
    verification_sha = subprocess.check_output(
        ["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    pending = subprocess.check_output(["git", "status", "--porcelain", "--",
        "scripts/verify_gateway_rollback.py", "scripts/deploy_gateway.py"],
        cwd=ROOT, text=True)
    if pending.strip():
        raise RuntimeError("Commit the Gateway rollback verifier before VM execution")
    with connect() as ssh:
        with ssh.open_sftp() as sftp, sftp.open(
                REMOTE_ROOT + "/gateway-verified.json") as stream:
            current = json.loads(stream.read())
        previous = current.get("previousVerified")
        validate_release(current)
        if not isinstance(previous, dict):
            raise RuntimeError("Gateway has no exact previous verified target")
        validate_release(previous)
        if current["gitSha"] == previous["gitSha"]:
            raise RuntimeError("Gateway rollback target equals the current target")
        try:
            deploy(ssh, previous)
            verify_public_surface(ssh)
        finally:
            deploy(ssh, current)
        verify_public_surface(ssh)
        verified_at = datetime.now(timezone.utc).isoformat()
        current.update(rollbackDrillCompleted=True, rollbackVerifiedAt=verified_at,
            rollbackPreviousGitSha=previous["gitSha"], restoredGitSha=current["gitSha"],
            publicSurfaceReverifiedAfterRollback=True, onlyGatewayPortPublished=True)
        with ssh.open_sftp() as sftp, sftp.open(
                REMOTE_ROOT + "/gateway-verified.json", "w") as stream:
            stream.write(json.dumps(current, ensure_ascii=False, indent=2))
    (ROOT / "docs/verification/gateway-deployment.json").write_text(
        json.dumps(current, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    evidence = {
        "verificationGitSha": verification_sha,
        "currentGitSha": current["gitSha"],
        "currentImageId": current["imageId"],
        "previousGitSha": previous["gitSha"],
        "previousImageId": previous["imageId"],
        "verifiedAt": verified_at,
        "checks": ["previous immutable image selected", "previous public route healthy",
            "previous internal route rejected", "current immutable image restored",
            "current public route and docs reverified", "only Gateway 18080 published"],
        "allPassed": True,
    }
    (ROOT / "docs/verification/gateway-rollback.json").write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("PASS: Gateway previous image rollback and current image restoration completed.")


if __name__ == "__main__":
    main()
