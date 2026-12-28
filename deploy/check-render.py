"""Isolated render test. No docker up, image export, or external calls."""
import json
from pathlib import Path
import runpy
import shutil
import subprocess
from tempfile import TemporaryDirectory
from unittest.mock import Mock, patch

ctl = runpy.run_path(str(Path(__file__).with_name("roamlyctl")))
cfg = ctl["config"](ctl["HERE"]/"env.example.yaml")
with TemporaryDirectory() as work:
    root = Path(work)
    for host in (cfg["host"], "192.168.100.47"):
        cfg["host"] = host
        spec = ctl["render"](root,cfg,999)
        assert len(spec["services"])==25
        for name,item in spec["services"].items():
            assert item["image"]==ctl["IMAGES"][name] and item["pull_policy"]=="never"
            assert item["labels"]["io.roamly.environment"]==cfg["environment"]
            assert item.get("ports",[])==([host+":18080:8080"] if name=="gateway" else [])
        assert "quota" not in json.dumps(spec)
        hashes = {p.name:ctl["digest"](p) for p in (root/"credentials").iterdir()}
        if host=="192.168.100.47":
            assert hashes==first
        first=hashes
    if shutil.which("docker"):
        subprocess.run(["docker","compose","-p","roamly-render-check","--env-file",root/"core/.env",
                        "-f",root/"compose.yaml","config","-q"],check=True)
        print("Compose config OK")
    print("25 service definitions and two gateway addresses OK. Credentials unchanged.")

    admin = root/"Roamly-admin-web"
    (admin/"scripts").mkdir(parents=True)
    (admin/"scripts/dev-cloud.mjs").touch()
    mini = root/"Roamly-miniapp/miniprogram/config"
    mini.mkdir(parents=True)
    (mini/"env.ts").touch()
    local = admin/".roamly-local.json"
    mono = {"host":cfg["host"],"environment":"","sshUser":"legacy","sshKey":""}
    local.write_text(json.dumps({"mono":mono}))
    ctl["clients"](cfg,root)
    assert json.loads(local.read_text())["mono"] == mono

    populate = ctl["populate"]
    for f in ("seed-dev.sql","schema-init.sql"):
        (root/"build/samples"/f).write_text("SELECT 1;")
    sql, stage = Mock(return_value="57"), Mock()
    with patch.dict(populate.__globals__, ROOT=root, query=sql, stage=stage):
        populate()
        assert all(c.args[0].startswith("SELECT") for c in sql.call_args_list)
        sql.reset_mock()
        sql.side_effect = ["0", "", "", "", ""]
        stage.side_effect = RuntimeError("test interruption")
        try:
            populate()
        except RuntimeError as err:
            assert str(err)=="test interruption"
        else:
            raise AssertionError("interruption expected")
        scratch = stage.call_args.args[1]
        assert scratch.startswith("roamly_seed_")
        assert sql.call_args_list[1].args[0].startswith("CREATE DATABASE "+scratch+" ")
        assert sql.call_args.args[0] == "DROP DATABASE "+scratch+";"

watch = runpy.run_path(str(ctl["HERE"]/"bootstrap/watch.py"))
history = {}
assess = watch["assess"]
assert assess(["mysql"], {}, history, 0) == []
assert assess(["mysql"], {}, history, 61) == [("mysql", "missing")]
rows = {"mysql":dict(id="one",state="running",health="healthy",restarts=0)}
assert not assess(["mysql"], rows, history, 70)
rows["mysql"]["restarts"] = 3
assert assess(["mysql"], rows, history, 100)==[("mysql","restart-loop")]
rows["mysql"]["id"]="two"
assert not assess(["mysql"], rows, history, 102)
quota = {"roamly-quota":dict(rows["mysql"])}
assert not assess(quota, quota, history, 0)
assert assess(quota, quota, history, 61) == [("roamly-quota","unexpected")]
quota["roamly-quota"]["state"] = "exited"
assert not assess(quota, quota, history, 140)
print("Missing, recovery and restart detection OK")
