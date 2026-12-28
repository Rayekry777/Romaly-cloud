"""Read only the labelled project and refresh short-lived Alertmanager events."""
import datetime as dt
import json
import ipaddress
from pathlib import Path
import subprocess
import sys
import time
import urllib.request

ROOT = Path.home() / "roamly-cloud"
NETWORK = "roamly-cloud_default"


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True, timeout=8).splitlines()


def assess(names, rows, history, now):
    events = []
    for name in names:
        row = rows.get(name)
        state = row["state"] if row else "missing"
        if name == "roamly-quota":
            state = "ok" if state in ("missing","exited") else "unexpected"
        elif state == "running":
            state = "unhealthy" if row["health"] == "unhealthy" else "ok"
        record = history.setdefault(name, {})
        if state != record.get("state"):
            record.update(state=state, since=now)
        if state != "ok" and now-record["since"] >= 60:
            events.append((name, state))
        if row and name != "roamly-quota":
            samples = record.get("samples", []) if record.get("id")==row["id"] else []
            samples = [(ts,n) for ts,n in samples if now-ts <= 300]
            samples.append((now,row["restarts"]))
            record.update(samples=samples,id=row["id"])
            if row["restarts"] - samples[0][1] >= 3:
                events.append((name, "restart-loop"))
    return events


def main():
    env=json.loads((ROOT/".roamly.json").read_text())["environment"]
    names=set(json.loads((ROOT/"build/deploy/images.lock").read_text())) | {"roamly-quota"}
    ids=docker("ps","-aq","--no-trunc","--filter","label=com.docker.compose.project=roamly-cloud",
               "--filter","label=io.roamly.environment="+env)
    fmt='{{index .Config.Labels "com.docker.compose.service"}} {{.Id}} {{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}} {{.RestartCount}}'
    rows={}
    for line in docker("inspect","--type=container","-f",fmt,*ids) if ids else []:
        name,key,state,health,count=line.split()
        if name in names:
            rows[name]=dict(id=key,state=state,health=health,restarts=int(count))
    path=ROOT/".watch.json"
    history=json.loads(path.read_text()) if path.exists() else {}
    events=assess(names,rows,history,time.time())
    tmp=path.with_suffix(".tmp")
    tmp.write_text(json.dumps(history))
    tmp.replace(path)
    if not events:return
    alertmanager = rows.get("alertmanager")
    if not alertmanager or alertmanager["state"] != "running":
        print("Alertmanager unavailable, active Roamly events:", sorted(events), file=sys.stderr)
        return
    ip=docker("inspect","--type=container","-f",'{{(index .NetworkSettings.Networks "'+NETWORK+'").IPAddress}}',
              alertmanager["id"])[0]
    if not ipaddress.IPv4Address(ip).is_private:raise ValueError("invalid network")
    until=(dt.datetime.now(dt.timezone.utc)+dt.timedelta(seconds=100)).isoformat()
    payload=[dict(labels=dict(alertname="RoamlyContainer: "+name+" "+state,job=name,
                              severity="critical",environment=env),endsAt=until) for name,state in events]
    req=urllib.request.Request("http://"+ip+":9093/api/v2/alerts",data=json.dumps(payload).encode(),
                               headers={"Content-Type":"application/json"})
    with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(req,timeout=5):
        print("Active Roamly container events",len(events))


if __name__=="__main__":
    main()
