"""Check final Markdown links, fences, catalogue coverage and source references offline."""
from __future__ import annotations

import json
from pathlib import Path
import re
import sys
from urllib.parse import unquote, urlsplit


ROOT = Path(__file__).resolve().parents[1]


def outside_fences(value: str) -> tuple[str, list[str]]:
    lines = []
    fences = []
    opened = None
    for line in value.splitlines():
        match = re.match(r"^\s*(`{3,}|~{3,})(.*)$", line)
        if match:
            marker = match[1]
            if opened is None:
                opened = marker[0]
                fences.append(match[2].strip())
            elif marker[0] == opened:
                opened = None
            continue
        if opened is None:
            lines.append(line)
    if opened:
        raise ValueError("Unclosed fenced code block")
    return "\n".join(lines), fences


def anchors(value: str) -> set[str]:
    found = set()
    repeated = {}
    clean, _ = outside_fences(value)
    for heading in re.findall(r"^#{1,6}\s+(.+)$", clean, re.M):
        slug = re.sub(r"[^\w\-\s]", "", heading.replace("`", "").lower())
        slug = slug.replace(" ", "-")
        count = repeated.get(slug, 0)
        repeated[slug] = count + 1
        found.add(slug + (f"-{count}" if count else ""))
    return found


def check() -> dict:
    files = [ROOT / name for name in ("README.md", "BACKEND_DEVELOPMENT.md", "DATABASE_SCHEMA.md")]
    files += sorted((ROOT / "docs").rglob("*.md"))
    errors = []
    checked_links = 0
    diagrams = 0
    for path in files:
        value = path.read_text(encoding="utf-8")
        try:
            text, fences = outside_fences(value)
        except ValueError as error:
            errors.append(f"{path.relative_to(ROOT)}: {error}")
            continue
        diagrams += fences.count("mermaid")
        for target in re.findall(r"\[[^\]]*\]\(([^\n)]+)\)", text):
            target = target.strip().strip("<>")
            parsed = urlsplit(target)
            if parsed.scheme or parsed.netloc:
                continue
            destination = path if not parsed.path else (path.parent / unquote(parsed.path)).resolve()
            if not destination.exists():
                errors.append(f"{path.relative_to(ROOT)}: missing link {target}")
                continue
            if parsed.fragment and destination.suffix == ".md":
                if unquote(parsed.fragment) not in anchors(destination.read_text(encoding="utf-8")):
                    errors.append(f"{path.relative_to(ROOT)}: missing anchor {target}")
            checked_links += 1
    ownership = json.loads((ROOT / "docs/table-ownership.json").read_text(encoding="utf-8"))
    schema = (ROOT / "DATABASE_SCHEMA.md").read_text(encoding="utf-8")
    technical = json.loads((ROOT / "docs/service-technical-tables.json").read_text(encoding="utf-8"))
    tables = {table for values in ownership.values() for table in values}
    tables |= {table for values in technical.values() for table in values}
    tables |= {"undo_log", "event_outbox", "event_consumption", "command_deduplication",
               "shop_discovery_projection", "product_discovery_projection", "discovery_projection_checkpoint"}
    missing = [name for name in sorted(tables) if f"#### {name}\n" not in schema]
    errors += [f"Database catalogue misses {name}" for name in missing]
    for owner in ownership:
        migrations = ROOT / f"roamly-{owner}/src/main/resources/db/migration"
        version = max(int(path.name.split("__", 1)[0][1:]) for path in migrations.glob("V*__*.sql"))
        if f"### {owner}（V{version}）" not in schema:
            errors.append(f"Database version is stale: {owner}")
    config = (ROOT / "docs/CONFIGURATION.md").read_text(encoding="utf-8")
    for path in ROOT.glob("roamly-*/src/main/resources/application*.yml"):
        for variable in set(re.findall(r"\$\{([A-Z][A-Z0-9_]*)(?=[:}])",
                                       path.read_text(encoding="utf-8"))):
            if f"`{variable}`" not in config:
                errors.append(f"Configuration catalogue misses {variable}")
    return {"markdownFiles": len(files), "relativeLinks": checked_links,
            "mermaidBlocks": diagrams, "businessTables": sum(map(len, ownership.values())),
            "documentedTableKinds": len(tables), "errors": errors}


def main() -> None:
    result = check()
    print(json.dumps(result, ensure_ascii=False, indent=2))
    if result["errors"]:
        sys.exit(1)


if __name__ == "__main__":
    main()
