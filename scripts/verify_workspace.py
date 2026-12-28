"""Cross-check the five sibling projects without credentials or network access."""
import json
import re
import subprocess
import sys
from pathlib import Path

cloud = Path(__file__).resolve().parents[1]
parent = cloud.parent
mono = parent / "Roamly"
web = parent / "Roamly-admin-web"
mini = parent / "Roamly-miniapp"
merchant = parent / "Roamly-merchant-miniapp"


def read(path):
    return path.read_text(encoding="utf-8-sig")


def data(path):
    return json.loads(read(path))


def check(ok, reason):
    if not ok:
        raise SystemExit("FAIL: " + reason)


def operations(path):
    rows = data(path)
    result = {(row["method"], row["path"]) for row in rows}
    check(len(result) == len(rows), "duplicate operations in " + str(path))
    return result


for project in [mono, cloud, mini, merchant, web]:
    doc = read(project / "README.md")
    images = re.findall(r'<img src="(docs/screenshots/[^"]+)"', doc)
    check(images and all((project / name).is_file() for name in images), project.name + " screenshots")

subprocess.run([sys.executable, str(cloud / "scripts/verify_voice_core.py"), "--compare", str(mono)],
               check=True, stdout=subprocess.DEVNULL)
cases = data(cloud / "docs/assistant-cases.json")
check([c["id"] for c in cases] == [f"C{i:03d}" for i in range(1, 121)], "case IDs")
check(cases == data(mono / "docs/assistant-cases.json") == data(web / "src/utils/assistant-cases.json"),
      "assistant cases differ")
check(data(cloud / "deploy/inventory.json") == data(web / "scripts/inventory.json"), "service inventories differ")

baseline = cloud / "docs/baseline"
frozen = operations(baseline / "operations.json")
retired = operations(baseline / "retired-consumer-operations.json")
check(len(frozen) == 214 and len(retired) == 8 and retired < frozen, "registration baseline")
expected = frozen - retired
for name, size in [("storage-wechat", 17), ("voice", 26), ("ai-admin", 22)]:
    extra = operations(baseline / (name + "-operations.json"))
    check(len(extra) == size and not extra & (expected | retired), name + " extensions")
    expected |= extra
aliases = operations(baseline / "gateway-aliases.json")
routes = operations(cloud / "roamly-gateway/src/main/resources/routes/operations.json")
check(len(aliases) == 14 and not aliases & expected and routes == expected | aliases, "gateway routes")
contract = read(mono / "ray-server/src/test/java/com/ray/shared/contract/OpenApiAndAuthRuntimeTest.java")
body = contract.split("static Set<String> expectedOperations()", 1)[1].split(");", 1)[0]
declared = set(re.findall(r'"(GET|POST|PUT|DELETE|PATCH) (/v1/[^"]+)"', body))
check(declared == expected, "monolith operations differ from cloud")
model = re.search(r'export const snapshotModel = "([^"]+)"', read(web / "src/api/ai.ts")).group(1)
for path in [
    mono / "ray-server/src/main/java/com/ray/service/AiPolicy.java",
    cloud / "roamly-platform/src/main/java/com/roamly/platform/service/AiPolicy.java",
    cloud / "roamly-voice/src/main/java/com/roamly/voice/service/agent/AgentPolicy.java",
]:
    check(f'MODEL = "{model}"' in read(path), f"model mismatch in {path}")
check(model in read(cloud / "scripts/configure_agent129.py"), "deploy model mismatch")
print(f"PASS: {len(expected)} public operations + {len(aliases)} aliases, {len(cases)} cases, {model}")
