"""Verify the local voice contract, with optional cross-repository comparison."""
import argparse
import hashlib
import json
from pathlib import Path


def inventory(root):
    module = "ray-server" if (root / "ray-server").is_dir() else "roamly-voice"
    source = root / module / "src"
    paths = [source / "main/resources/voice/intent.txt"]
    for scope in ("main", "test"):
        for name in ("dialogue", "agent"):
            package = source / scope / "java/com/roamly/voice/service" / name
            if not package.is_dir():
                raise SystemExit(f"Missing source: {package}")
            paths.extend(sorted(package.rglob("*.java")))
    return {
        path.relative_to(source).as_posix(): hashlib.sha256(
            path.read_text(encoding="utf-8").encode("utf-8")
        ).hexdigest()
        for path in paths
    }


def verify(root):
    info = json.loads((root / "docs/voice-core.json").read_text(encoding="utf-8"))
    if inventory(root) != info["sha256"]:
        raise SystemExit(f"Voice core differs from reviewed manifest: {root}")
    return info


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare", type=Path)
    parser.add_argument("--refresh", metavar="VERSION")
    parser.add_argument("--source", help="Source revision or working-tree for local review")
    args = parser.parse_args()
    project = Path(__file__).resolve().parents[1]
    if args.refresh:
        if not args.source:
            parser.error("--refresh requires --source")
        data = {"protocol": "v1", "version": args.refresh, "source": args.source,
                "sha256": inventory(project)}
        (project / "docs/voice-core.json").write_text(
            json.dumps(data, indent=2) + "\n", encoding="utf-8"
        )
    local = verify(project)
    if args.compare and local != verify(args.compare.resolve()):
        raise SystemExit("Voice versions, source or contract files differ")
    print("PASS: voice", local["protocol"], local["version"], list(local["sha256"]))
