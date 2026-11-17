"""Deploy Support and verify missing multipart files keep the monolith 400 contract."""
from __future__ import annotations

from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess
import urllib.error
import urllib.request

import pymysql
import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_trade_redemption_confirmation import actual_openapi, capture, target, wait_for_discovery
from remote import HOST, REMOTE_ROOT, connect, execute
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / "roamly-support/target/roamly-support-1.0.0-SNAPSHOT.jar"
SOURCES = [
    "roamly-api", "roamly-infrastructure", "roamly-clients", "roamly-support",
    "pom.xml", "deploy/Dockerfile.runtime", "deploy/Healthcheck.java",
    "scripts/deploy_support_multipart_parity.py",
    "scripts/deploy_trade_redemption_confirmation.py", "scripts/artifact_integrity.py",
    "scripts/remote.py", "scripts/vm_tunnel.py",
]
PATHS = (
    "/api/v1/users/me/customer-service/tickets/1/attachments",
    "/api/v1/merchant/customer-service/tickets/1/attachments",
    "/api/v1/admin/customer-service/tickets/1/attachments",
)
HTTP_METHODS = {"get", "post", "put", "patch", "delete"}


def parse_env(path: Path) -> dict[str, str]:
    """Read ignored runtime values without copying them to evidence."""
    return dict(
        line.split("=", 1) for line in path.read_text(encoding="utf-8").splitlines()
        if line and not line.startswith("#"))


def support_counts(ssh, values: dict[str, str]) -> dict[str, int]:
    """Capture every Support business table count around the malformed requests."""
    ip = container_ip(ssh, "roamly-cloud-mysql-1")
    with forward(ssh, ip, 3306) as port, pymysql.connect(
        host="127.0.0.1", port=port, user="roamly_support",
        password=values["SUPPORT_DB_PASSWORD"], database="roamly_support",
    ) as database:
        with database.cursor() as cursor:
            cursor.execute("""
                SELECT table_name FROM information_schema.tables
                WHERE table_schema=DATABASE() AND table_name LIKE 'customer_service_%'
                ORDER BY table_name
            """)
            tables = [row[0] for row in cursor.fetchall()]
            result = {}
            for table in tables:
                cursor.execute(f"SELECT COUNT(*) FROM `{table}`")
                result[table] = cursor.fetchone()[0]
            return result


def malformed_uploads() -> dict[str, dict[str, object]]:
    """Call all three domains with an empty multipart body and invalid credentials."""
    boundary = "RoamlyParityBoundary"
    body = f"--{boundary}--\r\n".encode()
    results = {}
    for index, path in enumerate(PATHS):
        request = urllib.request.Request(
            f"http://{HOST}:18080{path}", data=body, method="POST",
            headers={
                "Authorization": f"Bearer parity-invalid-multipart-{index}",
                "Content-Type": f"multipart/form-data; boundary={boundary}",
                "X-Roamly-Request-Id": f"parity-multipart-{index}",
            },
        )
        try:
            response = urllib.request.urlopen(request, timeout=30)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            payload = json.loads(response.read().decode("utf-8"))
            results[path] = {"status": response.status, "code": payload.get("code")}
    return results


def assert_current_contract(results: dict[str, dict[str, object]]) -> None:
    """Require the common monolith-compatible error status and code."""
    for path, result in results.items():
        if result != {"status": 400, "code": "INVALID_PARAMETER"}:
            raise AssertionError(f"Multipart parity differs at {path}: {result}")


def public_operation_count(document: dict) -> int:
    """Count public HTTP operations instead of collapsing shared path items."""
    return sum(
        method in HTTP_METHODS and not path.startswith("/internal/")
        for path, item in document.get("paths", {}).items()
        for method in item
    )


def main() -> None:
    """Build, deploy, rollback and restore the corrected Support image."""
    sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if subprocess.check_output(
        ["git", "status", "--porcelain", "--", *SOURCES], cwd=ROOT, text=True).strip():
        raise SystemExit("Commit Support multipart parity sources and tooling first")
    maven = shutil.which("mvn.cmd") or shutil.which("mvn")
    if not maven:
        raise SystemExit("Maven executable not found")
    subprocess.run([
        maven, "--no-transfer-progress", "-pl", "roamly-support", "-am",
        "clean", "package", "-DskipTests",
    ], cwd=ROOT, check=True)
    shared = [
        ROOT / "roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar",
        ROOT / "roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar",
        ROOT / "roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar",
    ]
    require_embedded_dependencies(JAR, shared)
    subprocess.run([
        "javac", "--release", "21", "-d", str(ROOT / ".runtime"),
        str(ROOT / "deploy/Healthcheck.java"),
    ], check=True)
    values = parse_env(ROOT / ".runtime/cloud.env")

    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            current = json.loads(sftp.open(REMOTE_ROOT + "/support-verified.json").read())
            gateway = json.loads(sftp.open(REMOTE_ROOT + "/gateway-verified.json").read())
            compose = yaml.safe_load(sftp.open(current["release"] + "/compose.yaml").read())
        previous_release = current["release"]
        previous_image = current["imageId"]
        release = f"{REMOTE_ROOT}/releases/{sha}/support-multipart-parity"
        with ssh.open_sftp() as sftp:
            for directory in (f"{REMOTE_ROOT}/releases/{sha}", release):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            sftp.put(str(JAR), release + "/application.jar")
            sftp.put(str(ROOT / "deploy/Dockerfile.runtime"), release + "/Dockerfile")
            sftp.put(str(ROOT / ".runtime/Healthcheck.class"), release + "/Healthcheck.class")
        base = gateway["baseImage"]
        if not re.fullmatch(r"[a-z0-9./:_-]+@sha256:[a-f0-9]{64}", base):
            raise RuntimeError("Invalid immutable Java runtime image")
        if execute(ssh, f"cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} "
                        f"--label org.opencontainers.image.revision={sha} "
                        f"-t roamly-support:{sha} ."):
            raise RuntimeError("Support image build failed")
        image = capture(ssh, f"docker image inspect roamly-support:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r"sha256:[a-f0-9]{64}", image):
            raise RuntimeError("Invalid Support image ID")
        compose["services"]["support"]["image"] = image
        compose["services"]["support"]["pull_policy"] = "never"
        with ssh.open_sftp() as sftp, sftp.open(release + "/compose.yaml", "w") as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))

        command = f"cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env"
        before = support_counts(ssh, values)
        try:
            if execute(ssh, command + " config --quiet"):
                raise RuntimeError("Support parity Compose validation failed")
            target(ssh, release, "support")
            wait_for_discovery(ssh, ("support",))
            current_document = actual_openapi(ssh, "support")
            if public_operation_count(current_document) != 35:
                raise RuntimeError("Support OpenAPI surface is incomplete")
            first = malformed_uploads()
            assert_current_contract(first)
            if support_counts(ssh, values) != before:
                raise AssertionError("Malformed multipart requests changed Support business rows")

            target(ssh, previous_release, "support")
            wait_for_discovery(ssh, ("support",))
            rollback_image = capture(
                ssh, "docker inspect roamly-cloud-support-1 --format '{{.Image}}'")
            if rollback_image != previous_image:
                raise RuntimeError("Support rollback did not select the previous immutable image")

            target(ssh, release, "support")
            wait_for_discovery(ssh, ("support",))
            restored = malformed_uploads()
            assert_current_contract(restored)
            if support_counts(ssh, values) != before:
                raise AssertionError("Restored multipart requests changed Support business rows")

            host = json.loads(capture(
                ssh, "docker inspect roamly-cloud-support-1 --format '{{json .HostConfig}}'"))
            if not host["ReadonlyRootfs"] or host["PortBindings"]:
                raise RuntimeError("Support runtime isolation differs")
            published = [line for line in capture(
                ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                if "0.0.0.0:" in line or "[::]:" in line]
            if len(published) != 1 or not published[0].startswith(
                    "roamly-cloud-gateway-1|") or "18080" not in published[0]:
                raise RuntimeError("Published port isolation changed")
        except Exception:
            try:
                target(ssh, previous_release, "support")
                wait_for_discovery(ssh, ("support",))
            except Exception:
                pass
            raise

        evidence = {
            "gitSha": sha, "verifiedAt": datetime.now(timezone.utc).isoformat(),
            "imageId": image, "release": release, "allPassed": True,
            "paths": restored, "businessRowsUnchanged": True,
            "actualOpenApiVerified": True, "rollbackVerified": True,
            "previousGitSha": current["gitSha"], "previousImageId": previous_image,
            "readOnlyRootFilesystem": True, "publishedPorts": [18080],
            "credentialsExposed": False,
            "checks": [
                "three login domains return 400 INVALID_PARAMETER for missing multipart file",
                "all Support business table counts remain unchanged",
                "previous immutable image rollback and current image restore",
                "actual OpenAPI, read-only root and only Gateway 18080",
            ],
        }
        updated = dict(current)
        updated.update({
            "gitSha": sha, "imageId": image, "release": release,
            "verifiedAt": evidence["verifiedAt"],
            "multipartMissingFileParityVerified": True,
            "latestVerificationEvidence": "docs/verification/support-multipart-parity.json",
            "latestChecks": evidence["checks"],
        })
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + "/support-verified.json", "w") as stream:
                stream.write(json.dumps(updated, ensure_ascii=False, indent=2) + "\n")
        (ROOT / "docs/verification/support-multipart-parity.json").write_text(
            json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        (ROOT / "docs/verification/support-deployment.json").write_text(
            json.dumps(updated, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print("PASS: all three Support attachment domains return the monolith-compatible 400 contract after rollback restore.")


if __name__ == "__main__":
    main()
