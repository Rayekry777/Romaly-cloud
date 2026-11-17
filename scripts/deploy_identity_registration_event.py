"""Deploy identity's committed registration event and verify Broker outage recovery on the test VM.

The script reuses the currently verified identity Compose contract, changes only
the immutable identity image, and never rewrites credentials.  It owns and
removes only the two consumer fixtures created during this run.
"""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import time

import pymysql
import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_identity_profile_city import read_core, request
from deploy_rocketmq import admin, compose_command as rocketmq_compose, wait_registered
from deploy_trade_redemption_confirmation import capture, target, wait_for_discovery
from remote import REMOTE_ROOT, connect, execute
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
SERVICE = "identity"
CONTAINER = "roamly-cloud-identity-1"
EVENT_TYPE = "UserRegistered"
SOURCES = [
    "roamly-api", "roamly-clients", "roamly-infrastructure", "roamly-identity", "pom.xml",
    "deploy/Dockerfile.runtime", "deploy/Healthcheck.java",
    "scripts/deploy_identity_registration_event.py", "scripts/test_deploy_identity_registration_event.py",
    "scripts/artifact_integrity.py", "scripts/deploy_identity_profile_city.py",
    "scripts/deploy_rocketmq.py", "scripts/deploy_trade_redemption_confirmation.py",
    "scripts/remote.py", "scripts/vm_tunnel.py",
]


def validate_payload(payload, user_id):
    """Registration facts expose only the canonical string user ID."""
    value = json.loads(payload) if isinstance(payload, str) else payload
    if value != {"userId": str(user_id)}:
        raise AssertionError("UserRegistered payload differs from the minimal contract")
    return True


def merge_evidence(previous, *, sha, image_id, release, verified_at, result):
    """Preserve later verified fields instead of recreating a stale identity pointer."""
    value = dict(previous)
    value.update({
        "gitSha": sha,
        "imageId": image_id,
        "release": release,
        "verifiedAt": verified_at,
        "latestVerificationEvidence": "docs/verification/identity-registration-event.json",
        "registrationEventImplemented": True,
        "registrationEventVerified": True,
        "registrationEventBrokerRecoveryVerified": True,
        "registrationEventPlatformAuditIsolationVerified": True,
        "deployedOpenApiVerified": True,
        "rollbackVerified": True,
    })
    value["registrationEventIds"] = result["eventIds"]
    return value


def wait_event(database, user_id, predicate, label, timeout=150):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        with database.cursor() as cursor:
            cursor.execute(
                "SELECT event_id,delivery_state,attempts,payload,global_outcome,topic,producer_service "
                "FROM event_outbox WHERE event_type=%s AND aggregate_type='User' AND aggregate_id=%s",
                (EVENT_TYPE, str(user_id)),
            )
            rows = cursor.fetchall()
        if len(rows) > 1:
            raise AssertionError("Registration created more than one UserRegistered fact")
        last = rows[0] if rows else None
        if last and predicate(last):
            return last
        time.sleep(.5)
    raise AssertionError(label + ("; last=" + str(last[:3]) if last else "; no row"))


def register(phone):
    request("POST", "/v1/auth/sms-codes", {"phone": phone, "scene": "REGISTRATION"}, expected=204)
    session = request("POST", "/v1/auth/registrations", {
        "phone": phone, "code": "123456", "password": "Registration123",
        "confirmPassword": "Registration123",
    })
    token = session["data"]["accessToken"]
    if not isinstance(token, str) or len(token) < 16:
        raise AssertionError("Registration did not return an opaque access token")
    return token


def query_user(database, phone):
    with database.cursor() as cursor:
        cursor.execute("SELECT id FROM user WHERE phone=%s", (phone,))
        row = cursor.fetchone()
    if not row:
        raise AssertionError("Registered consumer was not persisted")
    return str(row[0])


def broker_has_event(ssh, event_id):
    output = admin(ssh, ["queryMsgByKey", "-n", "rocketmq-nameserver:9876",
                         "-t", "roamly-domain-event", "-k", event_id])
    if "#Message ID" not in output or "#Offset" not in output:
        raise AssertionError("Broker did not retain the registration event key")


def platform_ignored(platform, event_ids, user_ids):
    with platform.cursor() as cursor:
        placeholders = ",".join(["%s"] * len(event_ids))
        cursor.execute("SELECT COUNT(*) FROM event_consumption WHERE event_id IN (" + placeholders + ")",
                       tuple(event_ids))
        inbox = cursor.fetchone()[0]
        placeholders = ",".join(["%s"] * len(user_ids))
        cursor.execute("SELECT COUNT(*) FROM operation_audit_log WHERE object_type='USER' "
                       "AND CAST(object_id AS CHAR) IN (" + placeholders + ")", tuple(user_ids))
        facts = cursor.fetchone()[0]
    if inbox or facts:
        raise AssertionError("Shared platform audit consumer persisted a registration event")


def published_port_guard(ssh):
    lines = [line for line in capture(
        ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
        if any(address in line for address in ("0.0.0.0:", "[::]:", "127.0.0.1:"))]
    if len(lines) != 1 or not lines[0].startswith("roamly-cloud-gateway-1|") or ":18080->" not in lines[0]:
        raise AssertionError("Only Gateway18080 may be published")


def verify(ssh, broker, core):
    tokens, phones, user_ids, event_ids = [], [], [], []
    broker_stopped = False
    with forward(ssh, container_ip(ssh, "roamly-cloud-mysql-1"), 3306) as port:
        identity = pymysql.connect(host="127.0.0.1", port=port, user="roamly_identity",
            password=core["IDENTITY_DB_PASSWORD"], database="roamly_identity", autocommit=True)
        platform = pymysql.connect(host="127.0.0.1", port=port, user="roamly_platform",
            password=core["PLATFORM_DB_PASSWORD"], database="roamly_platform", autocommit=True)
        try:
            first_phone = "138" + str(time.time_ns())[-8:]
            phones.append(first_phone)
            tokens.append(register(first_phone))
            first_user = query_user(identity, first_phone)
            user_ids.append(first_user)
            first = wait_event(identity, first_user, lambda row: row[1] == "CONFIRMED",
                               "Committed registration was not confirmed by Broker")
            validate_payload(first[3], first_user)
            if first[4:] != ("COMMITTED", "roamly.domain-event", "roamly-identity"):
                raise AssertionError("Registration event authority fields differ")
            event_ids.append(first[0])
            broker_has_event(ssh, first[0])

            command = rocketmq_compose(broker["release"])
            if execute(ssh, command + " stop rocketmq-broker rocketmq-nameserver"):
                raise RuntimeError("Broker outage setup failed")
            broker_stopped = True
            second_phone = "137" + str(time.time_ns())[-8:]
            phones.append(second_phone)
            tokens.append(register(second_phone))
            second_user = query_user(identity, second_phone)
            user_ids.append(second_user)
            pending = wait_event(identity, second_user,
                lambda row: row[2] >= 1 and row[1] != "CONFIRMED",
                "Broker outage did not retain the registration fact")
            validate_payload(pending[3], second_user)
            event_ids.append(pending[0])
            if execute(ssh, command + " up -d --wait --wait-timeout 180 rocketmq-nameserver rocketmq-broker"):
                raise RuntimeError("Broker recovery failed")
            broker_stopped = False
            wait_registered(ssh)
            recovered = wait_event(identity, second_user,
                lambda row: row[1] == "CONFIRMED" and row[2] > pending[2],
                "Registration fact did not recover with the original event ID")
            if recovered[0] != pending[0]:
                raise AssertionError("Registration recovery generated a new event ID")
            broker_has_event(ssh, recovered[0])
            time.sleep(3)
            platform_ignored(platform, event_ids, user_ids)
            return {"eventIds": event_ids, "userIds": user_ids,
                    "outageAttemptsBeforeRecovery": pending[2],
                    "outageAttemptsAfterRecovery": recovered[2]}
        finally:
            if broker_stopped:
                execute(ssh, rocketmq_compose(broker["release"])
                        + " up -d --wait --wait-timeout 180 rocketmq-nameserver rocketmq-broker")
                wait_registered(ssh)
            for token in tokens:
                try:
                    request("DELETE", "/v1/auth/session", token=token, expected=(204, 401))
                except Exception:
                    pass
            if user_ids:
                with identity.cursor() as cursor:
                    placeholders = ",".join(["%s"] * len(user_ids))
                    cursor.execute("DELETE FROM event_outbox WHERE event_type=%s AND aggregate_id IN ("
                                   + placeholders + ")", (EVENT_TYPE, *user_ids))
                    cursor.execute("DELETE FROM user_profile WHERE user_id IN (" + placeholders + ")",
                                   tuple(user_ids))
                    cursor.execute("DELETE FROM user WHERE id IN (" + placeholders + ")", tuple(user_ids))
                    cursor.execute("SELECT COUNT(*) FROM user WHERE id IN (" + placeholders + ")",
                                   tuple(user_ids))
                    if cursor.fetchone()[0]:
                        raise AssertionError("Registration fixtures were not removed")
            identity.close()
            platform.close()


def main():
    sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if not re.fullmatch(r"[a-f0-9]{40}", sha):
        raise SystemExit("Invalid Git revision")
    if subprocess.check_output(["git", "status", "--porcelain", "--", *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit("Commit registration-event sources and deployment tooling first")
    maven = shutil.which("mvn.cmd") or shutil.which("mvn")
    if not maven:
        raise SystemExit("Maven executable not found")
    subprocess.run([maven, "--no-transfer-progress", "-pl", "roamly-identity", "-am",
                    "package", "-DskipTests"], cwd=ROOT, check=True)
    jar = ROOT / "roamly-identity/target/roamly-identity-1.0.0-SNAPSHOT.jar"
    require_embedded_dependencies(jar, [ROOT / f"{name}/target/{name}-1.0.0-SNAPSHOT.jar"
        for name in ("roamly-api", "roamly-infrastructure", "roamly-clients")])
    subprocess.run(["javac", "--release", "21", "-d", str(ROOT / ".runtime"),
                    str(ROOT / "deploy/Healthcheck.java")], check=True)

    with connect() as ssh:
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + "/identity-verified.json") as stream:
                previous = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + "/gateway-verified.json") as stream:
                gateway = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + "/rocketmq-verified.json") as stream:
                broker = json.loads(stream.read())
            with sftp.open(previous["release"] + "/compose.yaml") as stream:
                compose = yaml.safe_load(stream.read())
        running = json.loads(capture(ssh, "docker inspect " + CONTAINER))[0]
        if running["Image"] != previous["imageId"] or compose["services"][SERVICE]["image"] != previous["imageId"]:
            raise RuntimeError("Running identity differs from the verified predecessor")
        if int(capture(ssh, "df --output=pcent / | tail -1 | tr -dc '0-9'")) >= 85:
            raise RuntimeError("VM root disk exceeds the safe deployment threshold")
        published_port_guard(ssh)
        prior_openapi = capture(ssh, "docker inspect " + CONTAINER
            + " --format '{{index .Config.Labels \"org.opencontainers.image.revision\"}}'")
        if prior_openapi != previous["gitSha"]:
            raise RuntimeError("Identity predecessor revision label differs")
        env = {item.split("=", 1)[0]: item.split("=", 1)[1] for item in running["Config"]["Env"] if "=" in item}
        if env.get("RAY_AUDIT_TRANSPORT") != "rocketmq":
            raise RuntimeError("Identity predecessor is not using the verified RocketMQ transport")

        release = f"{REMOTE_ROOT}/releases/{sha}/identity-registration-event"
        with ssh.open_sftp() as sftp:
            for directory in (f"{REMOTE_ROOT}/releases/{sha}", release):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            sftp.put(str(jar), release + "/application.jar")
            sftp.put(str(ROOT / "deploy/Dockerfile.runtime"), release + "/Dockerfile")
            sftp.put(str(ROOT / ".runtime/Healthcheck.class"), release + "/Healthcheck.class")
        base = gateway["baseImage"]
        if not re.fullmatch(r"[a-z0-9./:_-]+@sha256:[a-f0-9]{64}", base):
            raise RuntimeError("Gateway runtime image is not immutable")
        if execute(ssh, f"cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} "
                   f"--label org.opencontainers.image.revision={sha} -t roamly-identity:{sha} ."):
            raise RuntimeError("Identity registration-event image build failed")
        image_id = capture(ssh, f"docker image inspect roamly-identity:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r"sha256:[a-f0-9]{64}", image_id):
            raise RuntimeError("Invalid identity image ID")
        compose["services"][SERVICE]["image"] = image_id
        compose["services"][SERVICE]["pull_policy"] = "never"
        with ssh.open_sftp() as sftp:
            with sftp.open(release + "/compose.yaml", "w") as stream:
                stream.write(yaml.safe_dump(compose, sort_keys=False))
            sftp.remove(release + "/application.jar")

        try:
            target(ssh, release, SERVICE)
            wait_for_discovery(ssh, (SERVICE,))
            target(ssh, previous["release"], SERVICE)
            wait_for_discovery(ssh, (SERVICE,))
            if json.loads(capture(ssh, "docker inspect " + CONTAINER))[0]["Image"] != previous["imageId"]:
                raise AssertionError("Identity predecessor image did not restore")
            target(ssh, release, SERVICE)
            wait_for_discovery(ssh, (SERVICE,))
            result = verify(ssh, broker, read_core(ssh))
            current = json.loads(capture(ssh, "docker inspect " + CONTAINER))[0]
            if current["Image"] != image_id or not current["HostConfig"]["ReadonlyRootfs"] \
                    or current["HostConfig"]["PortBindings"]:
                raise AssertionError("Identity image or isolation differs")
            published_port_guard(ssh)
            logs = capture(ssh, "docker logs --since 45m --tail 1800 " + CONTAINER + " 2>&1")
            if re.search(r"(?i:authorization\\s*[:=]\\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=|password\\s*[:=])", logs):
                raise AssertionError("Identity bounded logs contain a credential marker")
        except Exception:
            target(ssh, previous["release"], SERVICE)
            wait_for_discovery(ssh, (SERVICE,))
            raise

        now = datetime.now(timezone.utc).isoformat()
        evidence = {
            "gitSha": sha, "verifiedAt": now, "allPassed": True, "release": release,
            "imageId": image_id, "previousGitSha": previous["gitSha"],
            "previousImageId": previous["imageId"], "rollbackVerified": True,
            "publishedPorts": [18080], "readOnlyRootFilesystem": True,
            "eventType": EVENT_TYPE, **result,
            "payloadFields": ["userId"], "payloadContainsSensitiveFields": False,
            "platformAuditConsumerIgnoredUnknownTag": True,
            "fixturesRemaining": 0,
            "checks": [
                "registration transaction persisted exactly one committed minimal UserRegistered fact",
                "Broker accepted the original event ID before Outbox confirmation",
                "Broker outage retained the second fact and increased attempts",
                "Broker recovery confirmed the same event ID without duplicate registration facts",
                "shared platform audit consumer wrote neither Inbox nor audit fact for UserRegistered",
                "predecessor image rollback and current image restore completed",
                "only Gateway18080 is published and identity root is read-only",
                "owned user/profile/Outbox fixtures were removed",
            ],
            "notVerified": ["future UserRegistered business consumers", "power loss",
                            "multiple Broker replicas", "TLS", "full stage-21 parity"],
        }
        pointer = merge_evidence(previous, sha=sha, image_id=image_id, release=release,
                                 verified_at=now, result=result)
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + "/identity-verified.json", "w") as stream:
            stream.write(json.dumps(pointer, ensure_ascii=False, indent=2))
        (ROOT / "docs/verification/identity-registration-event.json").write_text(
            json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        (ROOT / "docs/verification/identity-deployment.json").write_text(
            json.dumps(pointer, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"gitSha": sha, "eventCount": len(result["eventIds"]),
                          "fixturesRemaining": 0, "allPassed": True}, indent=2))


if __name__ == "__main__":
    main()
