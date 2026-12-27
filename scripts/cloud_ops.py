"""Target-configurable, bounded SSH operations for an existing Roamly deployment."""
from __future__ import annotations

import argparse
from dataclasses import dataclass
import json
from pathlib import Path, PurePosixPath
import re
import shlex

import paramiko


APPLICATIONS = ("gateway", "identity", "merchant", "platform", "content",
                "product", "trade", "finance", "support", "discovery", "voice")
INFRASTRUCTURE = ("mysql", "redis", "nacos", "rocketmq-nameserver",
                  "rocketmq-broker", "seata-server", "seaweedfs", "xxl-job-admin",
                  "prometheus", "grafana", "alertmanager", "loki", "alloy", "tempo")
SERVICES = APPLICATIONS + INFRASTRUCTURE


def bounded_number(minimum: int, maximum: int):
    def convert(value: str) -> int:
        number = int(value)
        if not minimum <= number <= maximum:
            raise argparse.ArgumentTypeError(f"Expected {minimum}..{maximum}")
        return number
    return convert


@dataclass(frozen=True)
class Target:
    """Explicit SSH target; no fallback to the historical test machine."""
    host: str
    user: str
    root: str
    project: str
    port: int
    key: Path
    known_hosts: Path

    def validate(self) -> None:
        if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9.:-]*", self.host):
            raise ValueError("Invalid SSH host")
        if not re.fullmatch(r"[A-Za-z_][A-Za-z0-9_-]*", self.user):
            raise ValueError("Invalid SSH user")
        if not re.fullmatch(r"[a-z0-9][a-z0-9_-]*", self.project):
            raise ValueError("Invalid Compose project")
        path = PurePosixPath(self.root)
        if not path.is_absolute() or ".." in path.parts or len(path.parts) < 3:
            raise ValueError("Deployment root must be a specific absolute directory")
        if any(char in self.root for char in ("\n", "\r", "\0")):
            raise ValueError("Invalid deployment root")
        if not 1 <= self.port <= 65535:
            raise ValueError("Invalid SSH port")


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", required=True)
    parser.add_argument("--user", required=True)
    parser.add_argument("--root", required=True)
    parser.add_argument("--project", default="roamly-cloud")
    parser.add_argument("--port", type=int, default=22)
    parser.add_argument("--key", type=Path, required=True)
    parser.add_argument("--known-hosts", type=Path, default=Path.home() / ".ssh/known_hosts")
    actions = parser.add_subparsers(dest="action", required=True)
    actions.add_parser("preflight")
    actions.add_parser("status")
    actions.add_parser("config-check")
    for action in ("logs", "restart", "start", "stop"):
        command = actions.add_parser(action)
        command.add_argument("service", choices=SERVICES if action == "logs" else APPLICATIONS)
        if action == "logs":
            command.add_argument("--tail", type=bounded_number(1, 500), default=100)
            command.add_argument("--since", type=bounded_number(1, 60), default=10)
    return parser.parse_args(argv)


def remote_command(options, target: Target) -> str:
    """Construct only bounded allowlisted commands; never print environments."""
    target.validate()
    if options.action == "preflight":
        return ("docker version --format '{{.Server.Version}}' && docker compose version"
                + " && test -d " + shlex.quote(target.root)
                + " && df -Pk " + shlex.quote(target.root)
                + " && free -m")
    if options.action == "status":
        return ("docker ps -a --filter " + shlex.quote(
            "label=com.docker.compose.project=" + target.project)
            + " --format '{{.Names}}\t{{.Image}}\t{{.Status}}\t{{.Ports}}'")
    name = shlex.quote(target.project + "-" + getattr(options, "service", "") + "-1")
    if options.action == "logs":
        return ("docker logs --tail " + str(options.tail) + " --since "
                + str(options.since) + "m " + name)
    if options.action in ("restart", "start", "stop"):
        if options.service not in APPLICATIONS:
            raise ValueError("Lifecycle operations only permit application services")
        # Verify project/service labels before selecting an exact container.
        template = "{{index .Config.Labels \"com.docker.compose.project\"}}|{{index .Config.Labels \"com.docker.compose.service\"}}"
        expected = target.project + "|" + options.service
        return ("test \"$(docker inspect --format " + shlex.quote(template)
                + " " + name + ")\" = " + shlex.quote(expected)
                + " && docker " + options.action + " " + name)
    raise ValueError("Unsupported operation")


def capture(client, command: str) -> str:
    """Read a bounded remote result, excluding env and full manifest contents."""
    _, stdout, stderr = client.exec_command(command, timeout=120)
    output = stdout.read(1048576).decode("utf-8", errors="replace")
    error = stderr.read(65536).decode("utf-8", errors="replace")
    if stdout.channel.recv_exit_status():
        raise RuntimeError(error[-2000:] or "Remote operation failed")
    return output


def check_configs(client, target: Target) -> str:
    """Render each current application release quietly without creating containers."""
    checked = []
    with client.open_sftp() as sftp:
        for service in APPLICATIONS:
            with sftp.open(target.root + "/" + service + "-verified.json") as stream:
                manifest = json.loads(stream.read())
            release = manifest.get("release", "")
            base = PurePosixPath(target.root) / "releases"
            candidate = PurePosixPath(release)
            if ".." in candidate.parts or not candidate.is_relative_to(base) or candidate == base:
                raise ValueError("Release path is outside deployment releases")
            capture(client, "docker compose --project-name " + shlex.quote(target.project)
                    + " --env-file " + shlex.quote(target.root + "/core/.env")
                    + " -f " + shlex.quote(str(candidate / "compose.yaml"))
                    + " config --quiet")
            checked.append(service)
    return "PASS: configuration rendered for " + ", ".join(checked) + "\n"


def main() -> None:
    options = parse_args()
    target = Target(options.host, options.user, options.root, options.project,
                    options.port, options.key, options.known_hosts)
    target.validate()
    with paramiko.SSHClient() as client:
        client.load_host_keys(str(target.known_hosts))
        client.connect(target.host, port=target.port, username=target.user,
                       key_filename=str(target.key), look_for_keys=False,
                       allow_agent=False, timeout=10)
        if options.action == "config-check":
            print(check_configs(client, target), end="")
        else:
            print(capture(client, remote_command(options, target)), end="")


if __name__ == "__main__":
    main()
