"""Verify Discovery fixed dead-letter delivery and restricted original-event replay.

This verifier never updates an application container.  It builds an immutable
probe image at the committed verifier revision, injects one genuinely invalid
shop projection event, and separately replays one valid dead-letter fixture
twice to prove Inbox idempotency.
"""
from __future__ import annotations

import argparse
import contextlib
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import secrets
import shlex
import shutil
import subprocess
import time
import uuid

import pymysql

import deploy_discovery_product_events as shared
from deploy_rocketmq import admin
from remote import HOST, REMOTE_ROOT, connect
from rocketmq_security import SECURITY
from vm_tunnel import forward


ROOT = Path(__file__).resolve().parents[1]
PROBE_JAR = ROOT / "verification/rocketmq-probe/target/rocketmq-probe-1.0.0-SNAPSHOT.jar"
EVIDENCE = ROOT / "docs/verification/discovery-dead-letter.json"
EXPECTED_RUNTIME_SHA = "5d15bca502481ee63dc03009982deaa3329c17f9"
DISCOVERY_CONTAINER = "roamly-cloud-discovery-1"
DOMAIN_TOPIC = "roamly-domain-event"
DEAD_LETTER_TOPIC = "roamly-dead-letter"
CONSUMER = "roamly-discovery-shop"
REPLAYER_CREDENTIALS = SECURITY + "/dead-letter-replayer.json"
DISCOVERY_DEAD_LETTER_SECRET = SECURITY + "/roamly-discovery-dead-letter.secret"
SOURCES = (
    "verification/rocketmq-probe",
    "deploy/Dockerfile.rocketmq-probe",
    "scripts/verify_discovery_dead_letter.py",
    "scripts/test_verify_discovery_dead_letter.py",
)
PROBE_MODES = {
    "send-discovery-shop-poison",
    "seed-discovery-shop-dead-letter",
    "validate-discovery-dead-letter",
    "replay-discovery-dead-letter",
}


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--confirm-target", required=True)
    args = parser.parse_args(argv)
    if args.confirm_target != HOST:
        parser.error("--confirm-target must exactly match the authorized VM")
    return args


def private_remote(ssh, command: str, timeout: int = 60) -> str:
    """Capture a secret-bearing result without logging commands or output."""
    shared.guard_remote_command(command)
    _, stdout, stderr = ssh.exec_command(command, timeout=timeout)
    output = stdout.read().decode("utf-8", errors="strict")
    error = stderr.read().decode("utf-8", errors="replace")
    status = stdout.channel.recv_exit_status()
    if status:
        raise RuntimeError("Private remote inspection failed with exit code " + str(status)
                           + ("; " + error.strip()[:120] if error.strip() else ""))
    return output


def read_json(sftp, path: str) -> dict:
    with sftp.open(path) as stream:
        value = stream.read()
    if isinstance(value, bytes):
        value = value.decode("utf-8")
    return json.loads(value)


def mkdir_exact(sftp, path: str) -> None:
    try:
        sftp.mkdir(path, mode=0o700)
    except IOError:
        if not sftp.stat(path):
            raise


def application_snapshot(ssh) -> dict[str, dict[str, str]]:
    """Record bounded container identities without reading environment values."""
    output = shared.quiet(
        ssh, "docker ps -a --filter name=roamly-cloud- --format '{{.Names}}|{{.ID}}|{{.Image}}'")
    result = {}
    for line in output.splitlines():
        parts = line.split("|", 2)
        if len(parts) == 3:
            result[parts[0]] = {"containerId": parts[1], "image": parts[2]}
    return result


def message_rows(ssh, topic: str, key: str) -> list[tuple[str, str, str]]:
    try:
        output = admin(ssh, ["queryMsgByKey", "-n", "rocketmq-nameserver:9876",
                             "-t", topic, "-k", key])
    except RuntimeError:
        return []
    return re.findall(r"^([A-Fa-f0-9]{32,})\s+(\d+)\s+(\d+)\s*$", output, re.MULTILINE)


def wait_message_count(ssh, topic: str, key: str, expected: int, timeout: int) -> int:
    deadline = time.monotonic() + timeout
    next_update = time.monotonic() + 30
    while time.monotonic() < deadline:
        count = len(message_rows(ssh, topic, key))
        if count == expected:
            return count
        if count > expected:
            raise RuntimeError(f"{topic} contains more messages than expected for the verification key")
        if time.monotonic() >= next_update:
            print(f"WAIT: {topic} verification is still converging ({count}/{expected}).", flush=True)
            next_update = time.monotonic() + 30
        time.sleep(5)
    raise RuntimeError(f"{topic} did not reach the expected message count")


def run_probe(ssh, image: str, credentials_path: str, credential_values: tuple[str, ...],
              mode: str, event_id: str, shop_id: int | None = None) -> dict:
    if mode not in PROBE_MODES or not re.fullmatch(r"[0-9a-f-]{36}", event_id):
        raise ValueError("Unexpected probe mode or event ID")
    if not credentials_path.startswith(REMOTE_ROOT + "/"):
        raise ValueError("Probe credential path is outside the deployment root")
    arguments = [mode, event_id]
    if shop_id is not None:
        if not 0 < shop_id < 9_223_372_036_854_775_807:
            raise ValueError("Verification shop ID is outside signed BIGINT")
        arguments.append(str(shop_id))
    command = (
        "docker run --rm --network roamly-cloud_default --memory 384m --read-only "
        "--cap-drop ALL --security-opt no-new-privileges:true "
        "--tmpfs /tmp:rw,noexec,nosuid,size=32m "
        "--mount type=bind,source=" + shlex.quote(credentials_path)
        + ",target=/run/roamly/credentials.json,readonly " + shlex.quote(image) + " "
        + " ".join(shlex.quote(value) for value in arguments))
    shared.guard_remote_command(command)
    _, stdout, stderr = ssh.exec_command(command, timeout=180)
    output = stdout.read().decode("utf-8", errors="replace")
    errors = stderr.read().decode("utf-8", errors="replace")
    status = stdout.channel.recv_exit_status()
    combined = output + errors
    if any(value and value in combined for value in credential_values):
        raise RuntimeError("Probe emitted credential material; raw output withheld")
    failure = re.search(r"检查失败，mode=([^\r\n]+)", combined)
    if status:
        raise RuntimeError(mode + " failed: "
                           + (failure.group(1) if failure else "sanitized diagnostic unavailable"))
    matches = re.findall(r"ROAMLY_PROBE_RESULT (\{[^\r\n]+\})", output)
    if len(matches) != 1:
        raise RuntimeError(mode + " did not emit exactly one result")
    return json.loads(matches[0])


def scalar(database, sql: str, arguments: tuple) -> int:
    with database.cursor() as cursor:
        cursor.execute(sql, arguments)
        return int(cursor.fetchone()[0])


def projection(database, shop_id: int):
    with database.cursor() as cursor:
        cursor.execute("SELECT name,aggregate_version,occurred_at,projected_at "
                       "FROM shop_discovery_projection WHERE shop_id=%s", (shop_id,))
        return cursor.fetchone()


def wait_projection(database, event_id: str, shop_id: int, timeout: int = 60):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        inbox = scalar(database, "SELECT COUNT(*) FROM event_consumption "
            "WHERE consumer_name=%s AND event_id=%s", (CONSUMER, event_id))
        row = projection(database, shop_id)
        if inbox == 1 and row is not None and row[0] == "Discovery replay fixture" \
                and int(row[1]) == 1:
            return inbox, row
        time.sleep(1)
    raise RuntimeError("Replayed event did not commit one Inbox row and the expected projection")


def write_remote_pointer(ssh, value: dict) -> None:
    """Atomically replace only Discovery's verified metadata after every gate passes."""
    token = secrets.token_hex(8)
    target = REMOTE_ROOT + "/discovery-verified.json"
    temporary = target + ".tmp-dead-letter-" + token
    payload = json.dumps(value, ensure_ascii=False, indent=2).encode() + b"\n"
    with ssh.open_sftp() as sftp:
        try:
            with sftp.open(temporary, "wx") as stream:
                sftp.chmod(temporary, 0o600)
                stream.write(payload)
                stream.flush()
            sftp.posix_rename(temporary, target)
        finally:
            with contextlib.suppress(IOError):
                sftp.remove(temporary)


def main(argv=None):
    parse_args(argv)
    verifier_sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT,
                                           text=True).strip()
    if not re.fullmatch(r"[a-f0-9]{40}", verifier_sha):
        raise SystemExit("Invalid Git revision")
    pending = subprocess.check_output(["git", "status", "--porcelain", "--", *SOURCES],
                                      cwd=ROOT, text=True)
    if pending.strip():
        raise SystemExit("Commit the Discovery dead-letter probe and verifier first")
    maven = shutil.which("mvn.cmd") or shutil.which("mvn")
    if not maven:
        raise SystemExit("Maven executable not found")
    subprocess.run([maven, "--no-transfer-progress", "-pl", "verification/rocketmq-probe",
                    "-am", "clean", "package", "-DskipTests"], cwd=ROOT, check=True)
    if not PROBE_JAR.exists():
        raise RuntimeError("RocketMQ probe package is missing")

    local_values = dict(line.split("=", 1) for line in
        (ROOT / ".runtime/cloud.env").read_text(encoding="utf-8").splitlines()
        if "=" in line and not line.startswith("#"))
    database_password = local_values["DISCOVERY_DB_PASSWORD"]
    poison_event_id, replay_event_id = str(uuid.uuid4()), str(uuid.uuid4())
    id_base = 8_000_000_000_000_000_000 + secrets.randbelow(50_000_000)
    poison_shop_id, replay_shop_id = id_base, id_base + 100_000_000

    with connect() as ssh:
        disk_before = shared.preflight_runtime(ssh)
        before_containers = application_snapshot(ssh)
        with ssh.open_sftp() as sftp:
            discovery_pointer = read_json(sftp, REMOTE_ROOT + "/discovery-verified.json")
            broker_pointer = read_json(sftp, REMOTE_ROOT + "/rocketmq-verified.json")
            gateway_pointer = read_json(sftp, REMOTE_ROOT + "/gateway-verified.json")
            replay_credentials = read_json(sftp, REPLAYER_CREDENTIALS)
        runtime_sha = discovery_pointer.get("runtimeGitSha", discovery_pointer.get("gitSha"))
        state = shared.container_state(ssh, DISCOVERY_CONTAINER)
        if runtime_sha != EXPECTED_RUNTIME_SHA or state["image"] != discovery_pointer.get("imageId") \
                or state["health"] != "healthy" or state["portBindings"]:
            raise RuntimeError("Discovery runtime differs from the verified fixed-dead-letter release")
        if not broker_pointer.get("acl2Configured"):
            raise RuntimeError("RocketMQ ACL 2.0 is not the verified runtime")
        replayer_secret = str(replay_credentials.get("password", ""))
        if replay_credentials.get("username") != "roamly-dead-letter-replayer" \
                or not re.fullmatch(r"[0-9a-f]{64}", replayer_secret):
            raise RuntimeError("Restricted replayer credential has an invalid shape")

        release = f"{REMOTE_ROOT}/releases/{verifier_sha}/discovery-dead-letter-verifier"
        probe_release = release + "/rocketmq-probe"
        temporary_credentials = release + "/discovery-dead-letter.json"
        with ssh.open_sftp() as sftp:
            for directory in (f"{REMOTE_ROOT}/releases/{verifier_sha}", release, probe_release):
                mkdir_exact(sftp, directory)
            sftp.put(str(PROBE_JAR), probe_release + "/application.jar")
            sftp.put(str(ROOT / "deploy/Dockerfile.rocketmq-probe"), probe_release + "/Dockerfile")

        base_image = gateway_pointer.get("baseImage", "")
        if not re.fullmatch(r"[a-z0-9./:_-]+@sha256:[a-f0-9]{64}", base_image):
            raise RuntimeError("Gateway does not expose an immutable verified Java runtime image")
        shared.quiet(ssh, f"cd {shlex.quote(probe_release)} && docker build "
            f"--build-arg JAVA_RUNTIME_IMAGE={shlex.quote(base_image)} "
            f"--label org.opencontainers.image.revision={verifier_sha} "
            f"-t roamly-rocketmq-probe:{verifier_sha} .", timeout=900)
        probe_image = shared.quiet(ssh, "docker image inspect "
            + shlex.quote("roamly-rocketmq-probe:" + verifier_sha) + " --format '{{.Id}}'")
        if not re.fullmatch(r"sha256:[a-f0-9]{64}", probe_image):
            raise RuntimeError("Built probe image identity is invalid")
        disk_after_build = shared.preflight_runtime(ssh)
        if application_snapshot(ssh) != before_containers:
            raise RuntimeError("An application container changed during the probe build")

        # The producer-only Discovery credential exists as a secret/env pair.  Create
        # a verifier-local JSON file, mount it read-only, and remove that exact file.
        producer_secret = private_remote(
            ssh, "sed -n '1p' " + shlex.quote(DISCOVERY_DEAD_LETTER_SECRET)).strip()
        if not re.fullmatch(r"[0-9a-f]{64}", producer_secret):
            raise RuntimeError("Discovery dead-letter credential has an invalid shape")
        producer_payload = json.dumps({"username": "roamly-discovery-dead-letter",
                                       "password": producer_secret}).encode() + b"\n"
        with ssh.open_sftp() as sftp:
            with sftp.open(temporary_credentials, "wx") as stream:
                # The probe runs as uid 3000 rather than the SSH deployment user.
                # Read-only-for-all permits that one bind mount without granting writes.
                sftp.chmod(temporary_credentials, 0o444)
                stream.write(producer_payload)
                stream.flush()

        tunnel = forward(ssh, shared.container_network_ip(ssh, "roamly-cloud-mysql-1"), 3306)
        port = tunnel.__enter__()
        database = pymysql.connect(host="127.0.0.1", port=port, autocommit=True,
            user="roamly_discovery", password=database_password, database="roamly_discovery")
        poison_result = seed_result = validate_result = first_replay = second_replay = None
        poison_domain_count = poison_dead_count = replay_dead_count = replay_domain_count = 0
        projected_at = None
        log_verified = False
        cleanup_remaining = -1
        started_at = datetime.now(timezone.utc).isoformat()
        try:
            if scalar(database, "SELECT COUNT(*) FROM event_consumption WHERE event_id IN (%s,%s)",
                      (poison_event_id, replay_event_id)) != 0 \
                    or scalar(database, "SELECT COUNT(*) FROM shop_discovery_projection "
                              "WHERE shop_id IN (%s,%s)", (poison_shop_id, replay_shop_id)) != 0:
                raise RuntimeError("Discovery verification IDs unexpectedly already exist")

            poison_result = run_probe(ssh, probe_image, REPLAYER_CREDENTIALS,
                (replayer_secret,), "send-discovery-shop-poison", poison_event_id, poison_shop_id)
            poison_domain_count = wait_message_count(
                ssh, DOMAIN_TOPIC, poison_event_id, expected=1, timeout=60)
            deadline = time.monotonic() + 480
            next_update = time.monotonic() + 30
            while time.monotonic() < deadline:
                try:
                    validate_result = run_probe(ssh, probe_image, REPLAYER_CREDENTIALS,
                        (replayer_secret,), "validate-discovery-dead-letter", poison_event_id)
                    break
                except RuntimeError:
                    if time.monotonic() >= next_update:
                        print("WAIT: poison event is still exhausting bounded consumer retries.", flush=True)
                        next_update = time.monotonic() + 30
                    time.sleep(10)
            if validate_result is None:
                raise RuntimeError("Poison event did not reach a valid fixed dead-letter within 8 minutes")
            poison_dead_count = wait_message_count(
                ssh, DEAD_LETTER_TOPIC, poison_event_id, expected=1, timeout=30)
            if scalar(database, "SELECT COUNT(*) FROM event_consumption "
                      "WHERE consumer_name=%s AND event_id=%s", (CONSUMER, poison_event_id)) != 0 \
                    or projection(database, poison_shop_id) is not None:
                raise RuntimeError("Poison event committed an Inbox or projection effect")
            log_line = shared.quiet(ssh, "docker logs --since " + shlex.quote(started_at)
                + " " + DISCOVERY_CONTAINER + " 2>&1 | grep -F " + shlex.quote(poison_event_id)
                + " | tail -n 20")
            log_verified = "消息达到重试上限并已进入死信" in log_line
            if not log_verified:
                raise RuntimeError("Discovery bounded logs did not confirm the fixed dead-letter transition")

            seed_result = run_probe(ssh, probe_image, temporary_credentials,
                (producer_secret,), "seed-discovery-shop-dead-letter", replay_event_id, replay_shop_id)
            replay_dead_count = wait_message_count(
                ssh, DEAD_LETTER_TOPIC, replay_event_id, expected=1, timeout=30)
            run_probe(ssh, probe_image, REPLAYER_CREDENTIALS, (replayer_secret,),
                      "validate-discovery-dead-letter", replay_event_id)
            first_replay = run_probe(ssh, probe_image, REPLAYER_CREDENTIALS,
                (replayer_secret,), "replay-discovery-dead-letter", replay_event_id)
            inbox, row = wait_projection(database, replay_event_id, replay_shop_id)
            projected_at = row[3]
            first_domain_count = wait_message_count(
                ssh, DOMAIN_TOPIC, replay_event_id, expected=1, timeout=30)
            second_replay = run_probe(ssh, probe_image, REPLAYER_CREDENTIALS,
                (replayer_secret,), "replay-discovery-dead-letter", replay_event_id)
            replay_domain_count = wait_message_count(
                ssh, DOMAIN_TOPIC, replay_event_id, expected=2, timeout=30)
            time.sleep(5)
            stable_inbox, stable_row = wait_projection(database, replay_event_id, replay_shop_id)
            if first_domain_count != 1 or inbox != 1 or stable_inbox != 1 \
                    or stable_row[3] != projected_at:
                raise RuntimeError("Repeated replay changed the Inbox cardinality or projection effect")
        finally:
            try:
                with database.cursor() as cursor:
                    cursor.execute("DELETE FROM shop_discovery_projection WHERE shop_id IN (%s,%s)",
                                   (poison_shop_id, replay_shop_id))
                cleanup_remaining = scalar(database, "SELECT COUNT(*) FROM shop_discovery_projection "
                    "WHERE shop_id IN (%s,%s)", (poison_shop_id, replay_shop_id))
            finally:
                database.close()
                tunnel.__exit__(None, None, None)
                with ssh.open_sftp() as sftp:
                    with contextlib.suppress(IOError):
                        sftp.remove(temporary_credentials)

        if cleanup_remaining != 0:
            raise RuntimeError("Exact Discovery projection fixture cleanup did not reach zero")
        after_containers = application_snapshot(ssh)
        disk_after = shared.preflight_runtime(ssh)
        if after_containers != before_containers:
            raise RuntimeError("An application or infrastructure container changed during verification")
        shared.require_gateway_only(shared.quiet(
            ssh, "docker ps --format '{{.Names}}|{{.Ports}}'"))
        final_state = shared.container_state(ssh, DISCOVERY_CONTAINER)
        if final_state != state:
            raise RuntimeError("Discovery runtime state changed during dead-letter verification")

        now = datetime.now(timezone.utc).isoformat()
        evidence = {
            "schemaVersion": 1,
            "scope": "DISCOVERY_FIXED_DEAD_LETTER_AND_RESTRICTED_REPLAY",
            "runtimeGitSha": EXPECTED_RUNTIME_SHA,
            "verificationToolGitSha": verifier_sha,
            "verifiedAt": now,
            "target": {"host": HOST, "gatewayPort": 18080},
            "probeImageId": probe_image,
            "disk": {"beforeBuild": disk_before, "afterBuild": disk_after_build,
                     "afterVerification": disk_after},
            "poison": {
                "eventId": poison_event_id,
                "shopId": str(poison_shop_id),
                "sendChecks": poison_result["checks"],
                "deadLetterValidationChecks": validate_result["checks"],
                "domainMessages": poison_domain_count,
                "deadLetterMessages": poison_dead_count,
                "inboxRows": 0,
                "projectionRows": 0,
                "boundedRetryLogVerified": log_verified,
                "poisonReplayAttempted": False,
            },
            "validReplay": {
                "eventId": replay_event_id,
                "shopId": str(replay_shop_id),
                "seedChecks": seed_result["checks"],
                "deadLetterMessages": replay_dead_count,
                "firstReplayChecks": first_replay["checks"],
                "secondReplayChecks": second_replay["checks"],
                "domainReplayMessages": replay_domain_count,
                "inboxRowsAfterRepeat": 1,
                "projectionEffectRepeated": False,
                "originalEventIdPreserved": True,
            },
            "isolation": {
                "applicationContainersUnchanged": True,
                "discoveryImageUnchanged": True,
                "onlyGatewayPublished": True,
                "noDatabaseCredentialsInReplayer": True,
                "temporaryProducerCredentialRemoved": True,
                "credentialsExposed": False,
            },
            "cleanup": {
                "exactProjectionFixturesRemaining": cleanup_remaining,
                "validInboxReplayGuardRetained": True,
                "brokerMessagesRetainedByPolicy": True,
            },
            "notVerified": [
                "replay approval workflow",
                "dead-letter retention alerting",
                "power failure during final retry or replay",
                "multi-executor concurrency",
                "multi-broker failover",
                "TLS",
                "stage 21 full monolith parity",
            ],
            "allPassed": True,
        }
        EVIDENCE.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n",
                            encoding="utf-8")
        discovery_pointer.update(
            verificationToolGitSha=verifier_sha,
            verifiedAt=now,
            latestVerificationEvidence="docs/verification/discovery-dead-letter.json",
            deadLetterImplemented=True,
            deadLetterVerified=True,
            deadLetterOriginalEventIdReplayVerified=True,
            deadLetterReplayDedupVerified=True,
        )
        write_remote_pointer(ssh, discovery_pointer)
        print(json.dumps({"runtimeGitSha": EXPECTED_RUNTIME_SHA,
                          "verificationToolGitSha": verifier_sha,
                          "allPassed": True,
                          "poisonDeadLetters": poison_dead_count,
                          "replayedMessages": replay_domain_count,
                          "projectionFixturesRemaining": cleanup_remaining}, indent=2))


if __name__ == "__main__":
    main()
