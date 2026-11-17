"""Pure safety and evidence-contract tests for the discovery VM acceptance gate."""
import importlib.util
import contextlib
import io
import inspect
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import MagicMock, call, patch
import json
import xml.etree.ElementTree as ET


PATH = Path(__file__).with_name("deploy_discovery_product_events.py")
sys.path.insert(0, str(PATH.parent))
SPEC = importlib.util.spec_from_file_location("deploy_discovery_product_events", PATH)
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class DiscoveryProductDeploymentContractTest(unittest.TestCase):
    def test_broker_outage_retry_keeps_sent_state_and_releases_lease(self):
        waiting = ("event", "SENT", 2, object(), None, None, object())
        self.assertTrue(MODULE.outbox_waits_for_retry_after_send_failure(waiting))
        for row in (
                None,
                ("event", "PENDING", 2, object(), None, None, object()),
                ("event", "SENT", 0, object(), None, None, object()),
                ("event", "SENT", 2, object(), "lease", object(), object()),
                ("event", "CONFIRMED", 2, object(), None, None, object())):
            with self.subTest(row=row):
                self.assertFalse(MODULE.outbox_waits_for_retry_after_send_failure(row))

    def test_artifact_dependencies_match_each_services_declared_reactor_libraries(self):
        namespace = {"m": "http://maven.apache.org/POM/4.0.0"}
        for name, expected in MODULE.EMBEDDED_MODULES.items():
            pom = ET.parse(MODULE.ROOT / f"roamly-{name}/pom.xml").getroot()
            declared = {item.findtext("m:artifactId", namespaces=namespace)
                        for item in pom.findall("m:dependencies/m:dependency", namespace)
                        if item.findtext("m:groupId", namespaces=namespace) == "com.roamly"}
            with self.subTest(service=name):
                self.assertEqual(set(expected), declared)
        self.assertNotIn("roamly-clients", MODULE.EMBEDDED_MODULES["discovery"])

    def test_artifact_integrity_still_checks_every_declared_shared_jar(self):
        with patch.object(MODULE, "require_embedded_dependencies") as verify:
            MODULE.verify_application_artifacts()
        self.assertEqual(len(MODULE.SERVICES), verify.call_count)
        for call, name in zip(verify.call_args_list, MODULE.SERVICES):
            self.assertEqual(MODULE.JARS[name], call.args[0])
            self.assertEqual([MODULE.ROOT / f"{module}/target/{module}-1.0.0-SNAPSHOT.jar"
                              for module in MODULE.EMBEDDED_MODULES[name]], call.args[1])

    def test_rejects_wrong_target(self):
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            MODULE.parse_args(["--confirm-target", "192.168.126.200"])
        args = MODULE.parse_args(["--confirm-target", MODULE.HOST])
        self.assertEqual(MODULE.HOST, args.confirm_target)

    def test_resume_parser_accepts_only_explicit_full_lowercase_revision(self):
        for invalid in ("a" * 39, "A" * 40, "HEAD", "../release"):
            with self.subTest(invalid=invalid), contextlib.redirect_stderr(io.StringIO()), \
                    self.assertRaises(SystemExit):
                MODULE.parse_args(["--confirm-target", MODULE.HOST, "--resume-built", invalid])
        args = MODULE.parse_args(["--confirm-target", MODULE.HOST, "--resume-built", "a" * 40])
        self.assertEqual("a" * 40, args.resume_built)
        self.assertIsNone(MODULE.parse_args(["--confirm-target", MODULE.HOST]).resume_built)

    def test_rejects_destructive_and_env_overwrite_commands(self):
        forbidden = [
            "docker compose down -v", "docker volume rm roamly-cloud_mysql-data",
            "docker system prune -af", "rm -rf /home/ub001/roamly-cloud",
            "docker builder prune -f", "docker image prune -af", "docker image rm old-image",
            "cp /tmp/example /home/ub001/roamly-cloud/core/.env",
            "mysql -e 'DROP DATABASE roamly_discovery'",
        ]
        for command in forbidden:
            with self.subTest(command=command), self.assertRaises(ValueError):
                MODULE.guard_remote_command(command)
        self.assertIn("--no-deps", MODULE.guard_remote_command(
            "docker compose up -d --no-deps product discovery"))

    def test_discovery_service_is_private_and_fails_closed(self):
        service = MODULE.discovery_service("sha256:" + "a" * 64,
                                           "/private/discovery.env",
                                           "/private/discovery-dead-letter.env")
        self.assertNotIn("ports", service)
        self.assertTrue(service["read_only"])
        self.assertEqual("true", service["environment"]["RAY_DISCOVERY_EVENTS_ENABLED"])
        self.assertEqual("${DISCOVERY_DB_PASSWORD:?}",
                         service["environment"]["DISCOVERY_DB_PASSWORD"])
        self.assertIn("/private/discovery.env", service["env_file"])
        self.assertIn("/private/discovery-dead-letter.env", service["env_file"])
        self.assertEqual(["ALL"], service["cap_drop"])

    def test_evidence_contract_does_not_claim_unverified_capabilities(self):
        evidence = MODULE.evidence_skeleton("a" * 40, "/release", {
            "product": "/old-product", "discovery": "/old-discovery"})
        self.assertFalse(evidence["allPassed"])
        self.assertFalse(evidence["transport"]["projectionApplied"])
        self.assertFalse(evidence["transport"]["fullTransactionBranchVerified"])
        self.assertFalse(evidence["transactionBranch"]["verified"])
        self.assertFalse(evidence["acl"]["administrationDenied"])
        self.assertFalse(evidence["rollback"]["databaseDowngraded"])
        self.assertFalse(evidence["rollback"]["volumesRemoved"])
        self.assertTrue(evidence["cleanup"]["exactFixtureIdsOnly"])
        self.assertIn("merchant ShopStatusChanged incremental projection", evidence["notVerified"])

    def test_first_deployment_requires_manifest_and_container_to_agree(self):
        self.assertTrue(MODULE.classify_first_deployment(False, False))
        self.assertFalse(MODULE.classify_first_deployment(True, True))
        for manifest, container in ((True, False), (False, True)):
            with self.subTest(manifest=manifest, container=container), \
                    self.assertRaises(RuntimeError):
                MODULE.classify_first_deployment(manifest, container)

    def test_evidence_separates_product_rollback_from_first_discovery_absence(self):
        evidence = MODULE.evidence_skeleton("a" * 40, "/release", {
            "product": "/old-product", "discovery": None})
        self.assertEqual({"firstDeployment": False, "previousAbsent": False},
                         evidence["discoveryDeployment"])
        rollback = evidence["rollback"]
        self.assertNotIn("oldShaHealthy", rollback)
        self.assertFalse(rollback["productOldShaHealthy"])
        self.assertFalse(rollback["productOldContractVerified"])
        self.assertFalse(rollback["discoveryPreviousAbsentRestored"])
        self.assertFalse(rollback["currentShaRestored"])
        self.assertFalse(rollback["databaseDowngraded"])
        self.assertFalse(rollback["volumesRemoved"])

    def test_first_deployment_restore_targets_only_old_product_and_removes_owned_discovery(self):
        ssh = object()
        previous = {"product": "/old/product", "discovery": None}
        current = {"product": {"imageId": "sha256:old-product"}, "discovery": None}
        images = {"product": "sha256:new-product", "discovery": "sha256:new-discovery"}
        with patch.object(MODULE, "target") as target, \
                patch.object(MODULE, "remove_created_discovery") as remove, \
                patch.object(MODULE, "container_state", return_value={
                    "image": "sha256:old-product", "health": "healthy",
                    "composeProject": "roamly-cloud", "composeService": "product"}), \
                patch.object(MODULE, "wait_services") as wait:
            result = MODULE.restore_previous_state(
                ssh, previous, current, images, True, True)

        target.assert_called_once_with(ssh, "/old/product", "product")
        remove.assert_called_once_with(ssh, "sha256:new-discovery", True)
        wait.assert_called_once_with(ssh, ("product",))
        self.assertEqual({"productOldShaHealthy": True,
                          "discoveryPreviousAbsentRestored": True}, result)
        self.assertNotIn("discoveryOldShaHealthy", result)

    def test_unowned_or_mismatched_discovery_is_never_removed(self):
        ssh = object()
        with patch.object(MODULE, "discovery_exists", return_value=True), \
                patch.object(MODULE, "container_state") as state, \
                patch.object(MODULE, "quiet") as quiet, self.assertRaisesRegex(
                    RuntimeError, "unowned Discovery"):
            MODULE.remove_created_discovery(ssh, "sha256:new-discovery", False)
        state.assert_not_called()
        quiet.assert_not_called()

        mismatches = (
            {"image": "sha256:other", "composeProject": "roamly-cloud",
             "composeService": "discovery"},
            {"image": "sha256:new-discovery", "composeProject": "other",
             "composeService": "discovery"},
            {"image": "sha256:new-discovery", "composeProject": "roamly-cloud",
             "composeService": "product"},
        )
        for container in mismatches:
            with self.subTest(container=container), \
                    patch.object(MODULE, "discovery_exists", return_value=True), \
                    patch.object(MODULE, "container_state", return_value=container), \
                    patch.object(MODULE, "quiet") as quiet, self.assertRaisesRegex(
                        RuntimeError, "ownership does not match"):
                MODULE.remove_created_discovery(ssh, "sha256:new-discovery", True)
            quiet.assert_not_called()

    def test_owned_first_deployment_discovery_is_stopped_removed_and_confirmed_absent(self):
        ssh = object()
        container = {"image": "sha256:new-discovery", "health": "healthy",
                     "composeProject": "roamly-cloud", "composeService": "discovery"}
        with patch.object(MODULE, "discovery_exists", side_effect=(True, False)) as exists, \
                patch.object(MODULE, "container_state", return_value=container), \
                patch.object(MODULE, "quiet") as quiet:
            MODULE.remove_created_discovery(ssh, "sha256:new-discovery", True)

        self.assertEqual(2, exists.call_count)
        self.assertEqual([
            call(ssh, "docker stop roamly-cloud-discovery-1"),
            call(ssh, "docker rm roamly-cloud-discovery-1"),
        ], quiet.call_args_list)
        commands = "\n".join(call.args[1] for call in quiet.call_args_list)
        for forbidden in ("-v", "volume", "image rm", "rmi"):
            with self.subTest(forbidden=forbidden):
                self.assertNotIn(forbidden, commands)

    def test_resume_revision_rejects_invalid_nonancestor_and_runtime_source_drift(self):
        runtime = "a" * 40
        tool = "b" * 40
        for invalid in ("a" * 39, "A" * 40, "not-a-sha"):
            with self.subTest(invalid=invalid), self.assertRaisesRegex(
                    RuntimeError, "lowercase40-character"):
                MODULE.validate_resume_revision(invalid, tool)

        with patch.object(MODULE.subprocess, "run",
                          return_value=SimpleNamespace(returncode=1)) as run, \
                self.assertRaisesRegex(RuntimeError, "not an ancestor"):
            MODULE.validate_resume_revision(runtime, tool)
        self.assertIn("--is-ancestor", run.call_args.args[0])

        responses = (SimpleNamespace(returncode=0), SimpleNamespace(returncode=1))
        with patch.object(MODULE.subprocess, "run", side_effect=responses) as run, \
                self.assertRaisesRegex(RuntimeError, "Runtime sources changed"):
            MODULE.validate_resume_revision(runtime, tool)
        diff = run.call_args_list[1].args[0]
        self.assertEqual(["git", "diff", "--quiet", runtime, tool, "--",
                          *MODULE.RUNTIME_SOURCES], diff)

    def test_find_resume_attempt_requires_same_revision_safe_preflight_evidence(self):
        runtime = "a" * 40
        release = (f"{MODULE.REMOTE_ROOT}/releases/{runtime}/"
                   "discovery-product-events")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            verification = root / "docs/verification"
            verification.mkdir(parents=True)
            with patch.object(MODULE, "ROOT", root), self.assertRaisesRegex(
                    RuntimeError, "No same-revision"):
                MODULE.find_resume_attempt(runtime)

            unsafe = {
                "gitSha": runtime, "release": release,
                "failureStage": "POST_BUILD_RUNTIME_PREFLIGHT",
                "applicationUpdateStarted": 0, "aclUpdateStarted": False,
                "previousReleasesRestored": True, "verifiedAt": "2026-11-05T01:00:00Z",
            }
            unsafe_path = verification / "discovery-product-events-attempt-unsafe.json"
            unsafe_path.write_text(json.dumps(unsafe), encoding="utf-8")
            with patch.object(MODULE, "ROOT", root), self.assertRaisesRegex(
                    RuntimeError, "no ACL/application update"):
                MODULE.find_resume_attempt(runtime)

            safe = {**unsafe, "applicationUpdateStarted": False,
                    "verifiedAt": "2026-11-05T02:00:00Z"}
            safe_path = verification / "discovery-product-events-attempt-safe.json"
            safe_path.write_text(json.dumps(safe), encoding="utf-8")
            with patch.object(MODULE, "ROOT", root):
                self.assertEqual(safe_path, MODULE.find_resume_attempt(runtime))

    @staticmethod
    def _resume_fixture(root, runtime):
        release = (f"{MODULE.REMOTE_ROOT}/releases/{runtime}/"
                   "discovery-product-events")
        path = root / "docs/verification/discovery-product-events-attempt-safe.json"
        path.parent.mkdir(parents=True)
        path.write_text(json.dumps({
            "gitSha": runtime, "release": release,
            "failureStage": "POST_BUILD_RUNTIME_PREFLIGHT",
            "applicationUpdateStarted": False, "aclUpdateStarted": False,
            "previousReleasesRestored": True,
            "postFailureObservation": {"preparedImageIds": {
                "product": "sha256:" + "b" * 64,
                "discovery": "sha256:" + "c" * 64}},
        }), encoding="utf-8")
        return release, path

    def test_resume_release_rejects_remote_and_image_jar_hash_mismatch(self):
        runtime = "a" * 40
        digest = "1" * 64
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            release, attempt = self._resume_fixture(root, runtime)
            with patch.object(MODULE, "ROOT", root), \
                    patch.object(MODULE, "hash_file", return_value=digest), \
                    patch.object(MODULE, "remote_file_sha256", return_value="2" * 64), \
                    patch.object(MODULE, "quiet") as inspect_image, \
                    patch.object(MODULE, "image_jar_sha256") as image_hash, \
                    self.assertRaisesRegex(RuntimeError, "local target.*remote JAR"):
                MODULE.verify_built_release(object(), runtime, release, attempt,
                                            "base@sha256:" + "e" * 64,
                                            "sha256:" + "f" * 64)
            inspect_image.assert_not_called()
            image_hash.assert_not_called()

            image_id = "sha256:" + "b" * 64
            with patch.object(MODULE, "ROOT", root), \
                    patch.object(MODULE, "hash_file", return_value=digest), \
                    patch.object(MODULE, "remote_file_sha256", return_value=digest), \
                    patch.object(MODULE, "quiet", return_value=image_id), \
                    patch.object(MODULE, "image_jar_sha256", return_value="3" * 64), \
                    self.assertRaisesRegex(RuntimeError, "image JAR checksum"):
                MODULE.verify_built_release(object(), runtime, release, attempt,
                                            "base@sha256:" + "e" * 64,
                                            "sha256:" + "f" * 64)

    def test_resume_release_accepts_exact_tags_and_three_matching_hashes(self):
        runtime = "a" * 40
        digest = "1" * 64
        image_ids = {
            "product": "sha256:" + "b" * 64,
            "discovery": "sha256:" + "c" * 64,
        }
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            release, attempt = self._resume_fixture(root, runtime)

            def inspect_image(_ssh, command):
                for service, image_id in image_ids.items():
                    if f"roamly-{service}:{runtime}" in command:
                        return image_id
                self.fail("Unexpected image inspect command: " + command)

            with patch.object(MODULE, "ROOT", root), \
                    patch.object(MODULE, "hash_file", return_value=digest) as local_hash, \
                    patch.object(MODULE, "remote_file_sha256", return_value=digest) as remote_hash, \
                    patch.object(MODULE, "quiet", side_effect=inspect_image) as inspect, \
                    patch.object(MODULE, "image_jar_sha256", return_value=digest) as image_hash, \
                    patch.object(MODULE, "image_file_sha256", return_value=digest) as health_hash, \
                    patch.object(MODULE, "image_runtime_metadata", return_value={
                        "revision": runtime, "baseLayerCount": 4, "imageLayerCount": 6}):
                images, proof = MODULE.verify_built_release(
                    object(), runtime, release, attempt, "base@sha256:" + "e" * 64,
                    "sha256:" + "f" * 64)

        self.assertEqual(image_ids, images)
        self.assertTrue(proof["verified"])
        self.assertEqual(set(MODULE.SERVICES), set(proof["services"]))
        self.assertEqual(3, local_hash.call_count)
        self.assertEqual(2, remote_hash.call_count)
        self.assertEqual(2, inspect.call_count)
        self.assertEqual(2, image_hash.call_count)
        self.assertEqual(2, health_hash.call_count)
        self.assertTrue(proof["ociRevisionLabelVerified"])
        self.assertTrue(proof["baseImageVerified"])
        for service in MODULE.SERVICES:
            service_proof = proof["services"][service]
            self.assertEqual(f"roamly-{service}:{runtime}", service_proof["tag"])
            self.assertEqual(digest, service_proof["localJarSha256"])
            self.assertEqual(digest, service_proof["remoteJarSha256"])
            self.assertEqual(digest, service_proof["imageJarSha256"])
            self.assertTrue(service_proof["offlineContainerNeverStarted"])
            self.assertTrue(service_proof["offlineContainerRemoved"])

    def test_resume_release_rejects_retagged_prepared_image(self):
        runtime = "a" * 40
        digest = "1" * 64
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            release, attempt = self._resume_fixture(root, runtime)
            with patch.object(MODULE, "ROOT", root), \
                    patch.object(MODULE, "hash_file", return_value=digest), \
                    patch.object(MODULE, "remote_file_sha256", return_value=digest), \
                    patch.object(MODULE, "quiet", return_value="sha256:" + "d" * 64), \
                    patch.object(MODULE, "image_jar_sha256") as image_hash, \
                    self.assertRaisesRegex(RuntimeError, "no longer references"):
                MODULE.verify_built_release(object(), runtime, release, attempt,
                                            "base@sha256:" + "e" * 64,
                                            "sha256:" + "f" * 64)
            image_hash.assert_not_called()

    def test_runtime_metadata_binds_revision_base_and_bounded_configuration(self):
        runtime = "a" * 40
        image = "sha256:" + "b" * 64
        config = (json.dumps(["java", "-jar", "/app/application.jar"])
                  + "|null|null|/app|10001:10001|" + runtime
                  + "|" + json.dumps(["layer-1", "layer-2", "application"]))
        with patch.object(MODULE, "quiet", side_effect=(
                config, json.dumps(["layer-1", "layer-2"]))) as query:
            metadata = MODULE.image_runtime_metadata(
                object(), image, runtime, "base@sha256:" + "e" * 64,
                "sha256:" + "f" * 64)
        self.assertEqual(runtime, metadata["revision"])
        self.assertEqual(2, metadata["baseLayerCount"])
        self.assertEqual(3, metadata["imageLayerCount"])
        self.assertEqual(2, query.call_count)

        wrong = config.replace("|" + runtime + "|", "|" + "c" * 40 + "|")
        with patch.object(MODULE, "quiet", side_effect=(
                wrong, json.dumps(["layer-1", "layer-2"]))), \
                self.assertRaisesRegex(RuntimeError, "revision label"):
            MODULE.image_runtime_metadata(
                object(), image, runtime, "base@sha256:" + "e" * 64,
                "sha256:" + "f" * 64)

    def test_runtime_metadata_uses_verified_gateway_prefix_when_base_tag_is_absent(self):
        runtime = "a" * 40
        image = "sha256:" + "b" * 64
        layers = ["base-1", "base-2", "base-3", "service"]
        reference = ["base-1", "base-2", "base-3", "gateway"]
        config = (json.dumps(["java", "-jar", "/app/application.jar"])
                  + "|null|null|/app|10001:10001|" + runtime
                  + "|" + json.dumps(layers))
        with patch.object(MODULE, "quiet", side_effect=(
                config, RuntimeError("base tag absent"), json.dumps(reference))):
            metadata = MODULE.image_runtime_metadata(
                object(), image, runtime, "base@sha256:" + "e" * 64,
                "sha256:" + "f" * 64)
        self.assertEqual("verified-gateway-common-prefix",
                         metadata["baseVerificationMethod"])
        self.assertEqual(3, metadata["baseLayerCount"])

    def test_pointer_publication_recovers_first_pointer_on_second_rename_failure(self):
        class Handle(io.BytesIO):
            def __init__(self, owner, path, mode, initial=b""):
                super().__init__(initial); self.owner, self.path, self.mode = owner, path, mode
            def __enter__(self):
                return self
            def __exit__(self, *_):
                if "w" in self.mode or "x" in self.mode:
                    self.owner.files[self.path] = self.getvalue()
                self.close()

        class Sftp:
            def __init__(self):
                self.files = {
                    MODULE.REMOTE_ROOT + "/product-verified.json": b'{"old":"product"}\n'}
                self.discovery_failed = False
            def __enter__(self): return self
            def __exit__(self, *_): return False
            def open(self, path, mode="r"):
                if mode == "r":
                    if path not in self.files: raise FileNotFoundError(path)
                    return Handle(self, path, mode, self.files[path])
                if "x" in mode and path in self.files: raise FileExistsError(path)
                return Handle(self, path, mode)
            def chmod(self, *_): pass
            def posix_rename(self, source, target):
                if target.endswith("discovery-verified.json") and not self.discovery_failed:
                    self.discovery_failed = True
                    raise OSError("injected second rename failure")
                self.files[target] = self.files.pop(source)
            def remove(self, path): self.files.pop(path)

        sftp = Sftp()
        ssh = SimpleNamespace(open_sftp=lambda: sftp)
        with self.assertRaisesRegex(RuntimeError, "prior pointers restored"):
            MODULE.publish_verified_pointers(ssh, {
                "product": {"new": "product"}, "discovery": {"new": "discovery"}})
        self.assertEqual(b'{"old":"product"}\n',
                         sftp.files[MODULE.REMOTE_ROOT + "/product-verified.json"])
        self.assertNotIn(MODULE.REMOTE_ROOT + "/discovery-verified.json", sftp.files)
        self.assertFalse(any(".tmp-" in path or ".restore-" in path for path in sftp.files))

    def test_image_jar_hash_helper_is_never_started_network_none_stream_only(self):
        source = inspect.getsource(MODULE.image_file_sha256)
        self.assertIn("docker create --name", source)
        self.assertIn("--network none", source)
        self.assertIn("--read-only", source)
        self.assertIn("--entrypoint java", source)
        self.assertNotIn("docker start", source)
        self.assertIn("docker cp {created}:{path} -", source)
        self.assertIn('tarfile.open(fileobj=output, mode="r|*")', source)
        self.assertIn("docker rm \" + created", source)

    def test_main_resume_verifies_artifacts_then_runtime_gate_without_build_or_upload(self):
        runtime, tool = "a" * 40, "b" * 40
        previous = MODULE.REMOTE_ROOT + "/releases/" + "c" * 40 + "/product"
        release = MODULE.REMOTE_ROOT + "/releases/" + runtime + "/discovery-product-events"
        attempt = MODULE.ROOT / "docs/verification/discovery-product-events-attempt-safe.json"
        sftp, ssh = MagicMock(), MagicMock()
        sftp.__enter__.return_value = sftp
        ssh.open_sftp.return_value = sftp
        context = MagicMock()
        context.__enter__.return_value = ssh
        values = {
            MODULE.REMOTE_ROOT + "/product-verified.json": json.dumps({
                "release": previous, "imageId": "sha256:" + "c" * 64}),
            MODULE.REMOTE_ROOT + "/gateway-verified.json": json.dumps({
                "baseImage": "eclipse-temurin@sha256:" + "e" * 64,
                "imageId": "sha256:" + "8" * 64}),
            MODULE.REMOTE_ROOT + "/rocketmq-verified.json": json.dumps({
                "imageId": "sha256:" + "f" * 64}),
            MODULE.REMOTE_ROOT + "/finance-verified.json": json.dumps({
                "imageId": "sha256:" + "9" * 64, "databaseMigration": "V9"}),
            previous + "/compose.yaml": "name: roamly-cloud\nservices:\n  product: {}\n",
        }

        def read_only_baseline(path, *args):
            if path == MODULE.REMOTE_ROOT + "/discovery-verified.json":
                raise FileNotFoundError(path)
            self.assertFalse(args, "Resume must not open remote files for writing before its gates")
            return io.StringIO(values[path])

        sftp.open.side_effect = read_only_baseline
        order = []
        proof = {"verified": True, "services": {name: {} for name in MODULE.SERVICES}}
        images = {name: "sha256:" + digit * 64
                  for name, digit in zip(MODULE.SERVICES, ("1", "2"))}
        sentinel = RuntimeError("stop at the final read-only runtime gate")

        def verify(*args):
            order.append("artifacts")
            self.assertEqual((ssh, runtime, release, attempt,
                              "eclipse-temurin@sha256:" + "e" * 64,
                              "sha256:" + "8" * 64), args)
            return images, proof

        def final_gate(*args):
            order.append("runtime-gate")
            self.assertEqual((tool, {"requested": True, **proof}), args[-2:])
            raise sentinel

        with patch.object(MODULE.subprocess, "check_output", side_effect=(tool, "")), \
                patch.object(MODULE.subprocess, "run") as build, \
                patch.object(MODULE.shutil, "which") as maven, \
                patch.object(MODULE, "validate_resume_revision") as revisions, \
                patch.object(MODULE, "find_resume_attempt", return_value=attempt), \
                patch.object(MODULE, "verify_application_artifacts") as embedded, \
                patch.object(MODULE, "connect", return_value=context), \
                patch.object(MODULE, "preflight_runtime", return_value={}), \
                patch.object(MODULE, "discovery_exists", return_value=False), \
                patch.object(MODULE, "actual_service_openapi", return_value={}), \
                patch.object(MODULE, "application_snapshot", return_value={}), \
                patch.object(MODULE, "finance_runtime_guard", return_value={
                    "imageId": "sha256:" + "9" * 64, "databaseMigration": "V9"}), \
                patch.object(MODULE, "verify_built_release", side_effect=verify), \
                patch.object(MODULE, "postbuild_runtime_gate", side_effect=final_gate), \
                patch.object(MODULE, "quiet") as remote, \
                patch.object(MODULE, "ensure_discovery_acl") as acl, \
                self.assertRaises(RuntimeError) as raised:
            MODULE.main(["--confirm-target", MODULE.HOST, "--resume-built", runtime])
        self.assertIs(sentinel, raised.exception)
        self.assertEqual(["artifacts", "runtime-gate"], order)
        revisions.assert_called_once_with(runtime, tool)
        embedded.assert_called_once_with()
        self.assertEqual(1, build.call_count)
        self.assertEqual("javac", Path(build.call_args.args[0][0]).name.lower())
        maven.assert_not_called()
        sftp.put.assert_not_called()
        sftp.mkdir.assert_not_called()
        remote.assert_not_called()
        acl.assert_not_called()

    def test_acl_probe_has_exact_sub_only_resources_and_denials(self):
        source = MODULE.ACL_PROBE_SOURCE
        self.assertIn('"Topic:"+TOPIC', source)
        self.assertIn('"Group:"+GROUP', source)
        self.assertIn('List.of("Sub")', source)
        self.assertIn('DUSER="roamly-discovery-dead-letter"', source)
        self.assertIn('de.setActions(new ArrayList<>(List.of("Pub")))', source)
        self.assertIn('deadWriter.send(new Message(DTOPIC', source)
        self.assertIn('denied(()->deadWriter.send(new Message(TOPIC', source)
        self.assertIn('DefaultMQProducer writer', source)
        self.assertIn('discovery-cross-group-denied', source)
        self.assertIn('admin.getAcl(BROKER,"User:"+USER)', source)
        self.assertNotIn('examineBrokerClusterInfo', source)
        self.assertIn('code(expected)!=16', source)
        self.assertIn('productWrite(read("/run/roamly/product.env"))', source)
        self.assertIn('result.getSendStatus()!=SendStatus.SEND_OK', source)
        self.assertIn("Existing Product publisher account or Broker write path is unavailable",
                      PATH.read_text(encoding="utf-8"))

    def test_embedded_acl_probe_compiles_against_rocketmq_531(self):
        javac = shutil.which("javac")
        repository = Path.home() / ".m2/repository/org/apache/rocketmq"
        jars = sorted(path for path in repository.glob("*/5.3.1/*.jar")
                      if not path.name.endswith("-sources.jar"))
        if not javac or not jars:
            self.skipTest("JDK or RocketMQ 5.3.1 local artifacts unavailable")
        with tempfile.TemporaryDirectory(prefix="roamly-discovery-acl-") as directory:
            source = Path(directory) / "DiscoveryAclProbe.java"
            source.write_text(MODULE.ACL_PROBE_SOURCE, encoding="utf-8")
            completed = subprocess.run([javac, "--release", "21", "-cp",
                os.pathsep.join(map(str, jars)), "-d", directory, str(source)],
                capture_output=True, check=False)
            diagnostic = (completed.stderr or b"").decode("utf-8", errors="replace")
            self.assertEqual(0, completed.returncode,
                msg="Embedded RocketMQ ACL probe did not compile: " + diagnostic[-1000:])

    def test_fixture_cleanup_is_exact_not_prefix_or_range_based(self):
        source = PATH.read_text(encoding="utf-8")
        self.assertNotIn("DELETE FROM event_consumption WHERE consumer_name=%s", source)
        self.assertIn("inboxReplayGuardsRetained", source)
        self.assertIn("DELETE FROM product_discovery_projection WHERE product_id IN", source)
        self.assertIn("DELETE FROM event_outbox WHERE event_id IN", source)
        self.assertIn("DELETE FROM voucher_product WHERE id=%s AND shop_id=%s", source)
        self.assertIn("DELETE FROM shop WHERE id=%s AND name=%s", source)
        self.assertNotIn("DELETE FROM event_outbox WHERE event_id LIKE", source)
        self.assertNotRegex(source.upper(), r"(?:CURSOR\.EXECUTE|QUIET)\([^\n]*TRUNCATE\s")

    def test_source_contains_required_recovery_and_rollback_gates(self):
        source = PATH.read_text(encoding="utf-8")
        for marker in ("Duplicate business eventId", "Old version/time synthetic event", "docker restart",
                       "consumer outage", "Broker outage", "old SHA rollback",
                       "current SHA restored", "only Gateway 18080"):
            with self.subTest(marker=marker):
                self.assertIn(marker, source)
        for forbidden in ("docker compose down", "docker volume rm", "down -v"):
            self.assertNotIn(forbidden, source.lower())

    def test_only_bounded_docker_inspection_is_used(self):
        source = PATH.read_text(encoding="utf-8")
        inspect_lines = [line.strip() for line in source.splitlines()
                         if 'docker inspect' in line and not line.lstrip().startswith('#')]
        # Network IP, bounded runtime state and never-started resume artifact state.
        self.assertEqual(3, len(inspect_lines))
        self.assertTrue(all("--format" in line for line in inspect_lines))
        self.assertNotIn("docker inspect " + '" + CONTAINERS', source)

    def test_all_published_bindings_are_parsed(self):
        output = ("roamly-cloud-gateway-1|0.0.0.0:18080->8080/tcp, [::]:18080->8080/tcp\n"
                  "roamly-cloud-product-1|8080/tcp\n"
                  "bad-extra|127.0.0.1:19090->9090/tcp")
        bindings = MODULE.published_bindings(output)
        self.assertEqual([18080, 18080, 19090], [item["hostPort"] for item in bindings])
        self.assertEqual({"roamly-cloud-gateway-1", "bad-extra"},
                         {item["container"] for item in bindings})
        with self.assertRaises(AssertionError):
            MODULE.require_gateway_only(output)
        accepted = MODULE.require_gateway_only(
            "roamly-cloud-gateway-1|0.0.0.0:18080->8080/tcp, [::]:18080->8080/tcp\n"
            "roamly-cloud-product-1|8080/tcp")
        self.assertEqual({18080}, {item["hostPort"] for item in accepted})

    def test_business_production_is_not_directly_forged(self):
        source = PATH.read_text(encoding="utf-8")
        self.assertIn('request("POST", "/v1/merchant/voucher-products"', source)
        self.assertIn('request("PUT", f"/v1/merchant/voucher-products/{product_id}"', source)
        self.assertNotIn("INSERT INTO voucher_product", source)
        self.assertIn("fullTransactionBranchVerified=False", source)
        self.assertIn("Seata XID transaction branch intentionally remains unclaimed", source)
        self.assertNotIn("productDiscoveryOutboxVerified=True", source)
        self.assertIn("productLocalDiscoveryOutboxVerified=True", source)

    def test_same_version_and_effect_rollback_gates_exist(self):
        source = PATH.read_text(encoding="utf-8")
        for marker in ("projected_at - timedelta(microseconds=1)",
                       "projected_at + timedelta(microseconds=1)",
                       "Inbox/effect local transaction did not roll back together",
                       "Poison-message replay guard did not remain effect-free"):
            self.assertIn(marker, source)

    def test_runtime_preflight_and_failure_evidence_are_fail_closed(self):
        source = PATH.read_text(encoding="utf-8")
        self.assertIn("used_percent >= 75", source)
        self.assertIn("15 * 1024 * 1024", source)
        self.assertIn('broker["health"] != "healthy"', source)
        self.assertIn("discovery-product-events-attempt-", source)
        self.assertIn('"previousReleasesRestored": not failed', source)
        self.assertIn('"cleanup": cleanup_report', source)

    def test_gateway_probe_uses_the_real_product_bootstrap_path(self):
        source = PATH.read_text(encoding="utf-8")
        self.assertIn("/api/internal/v1/discovery/bootstrap/products?afterId=0&limit=1", source)
        self.assertNotIn("/api/internal/v1/products/1/discovery-snapshot", source)

    def test_postbuild_gate_runs_before_acl_and_keeps_old_healthy_images_on_failure(self):
        source = PATH.read_text(encoding="utf-8")
        self.assertLess(source.index("postbuild = postbuild_runtime_gate("),
                        source.index("acl_env, dead_letter_env = ensure_discovery_acl("))
        previous = {name: "/old/" + name for name in MODULE.SERVICES}
        current = {name: {"imageId": "sha256:old-" + name} for name in MODULE.SERVICES}
        states = {MODULE.CONTAINERS[name]: {"image": current[name]["imageId"], "health": "healthy"}
                  for name in MODULE.SERVICES}
        original = RuntimeError("disk reached91percent")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "docs/verification").mkdir(parents=True)
            with patch.object(MODULE, "ROOT", root), \
                    patch.object(MODULE, "preflight_runtime", side_effect=original), \
                    patch.object(MODULE, "container_state", side_effect=lambda _, name: states[name]), \
                    patch.object(MODULE, "target") as restore:
                with self.assertRaises(RuntimeError) as raised:
                    MODULE.postbuild_runtime_gate(object(), "a" * 40, "/release", previous,
                        current, {}, "b" * 40, {"requested": True, "verified": True})
                self.assertIs(original, raised.exception)
                restore.assert_not_called()
            files = list((root / "docs/verification").glob("discovery-product-events-attempt-*.json"))
            self.assertEqual(1, len(files))
            evidence = json.loads(files[0].read_text(encoding="utf-8"))
            self.assertEqual("POST_BUILD_RUNTIME_PREFLIGHT", evidence["failureStage"])
            self.assertTrue(evidence["previousReleasesRestored"])
            self.assertFalse(evidence["cacheImagesOrVolumesRemoved"])
            self.assertFalse(evidence["applicationUpdateStarted"])
            self.assertEqual("a" * 40, evidence["runtimeGitSha"])
            self.assertEqual("b" * 40, evidence["verificationToolGitSha"])
            self.assertEqual({"requested": True, "verified": True}, evidence["buildResume"])

    def test_postbuild_gate_returns_successful_read_only_observation(self):
        observation = {"rootUsedPercent": 90, "rootAvailableKiB": 20_000_000, "brokerHealthy": True}
        with patch.object(MODULE, "preflight_runtime", return_value=observation), \
                patch.object(MODULE, "target") as restore:
            self.assertIs(observation, MODULE.postbuild_runtime_gate(object(), "a" * 40, "/release", {}, {}, {}))
            restore.assert_not_called()


if __name__ == "__main__":
    unittest.main()
