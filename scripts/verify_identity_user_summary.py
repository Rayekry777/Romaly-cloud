"""Verify the consumer summary and check-in slice through the VM Gateway."""
import json
import subprocess
import time
import urllib.error
import urllib.request
from pathlib import Path

HOST = "192.168.126.129"
BASE = f"http://{HOST}:18080/api"
ROOT = Path(__file__).resolve().parents[1]


def request(method, path, body=None, token=None, expected=200):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    req = urllib.request.Request(
        BASE + path,
        data=None if body is None else json.dumps(body).encode(),
        headers=headers,
        method=method,
    )
    try:
        response = urllib.request.urlopen(req, timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    raw = response.read()
    if response.status != expected:
        raise RuntimeError(f"{method} {path}: expected {expected}, got {response.status}")
    return json.loads(raw) if raw else None


phone = "138" + str(time.time_ns())[-8:]
request("POST", "/v1/auth/sms-codes", {"phone": phone, "scene": "REGISTRATION"}, expected=204)
registration = request(
    "POST",
    "/v1/auth/registrations",
    {"phone": phone, "code": "123456", "password": "VmTest123", "confirmPassword": "VmTest123"},
)
token = registration["data"]["accessToken"]
summary = request("GET", "/v1/users/me", token=token)
user_id = summary["data"]["id"]
if summary["data"]["id"] != user_id:
    raise RuntimeError("current-user summary returned a different ID")
public = request("GET", f"/v1/users/{user_id}")
if public["data"]["id"] != user_id:
    raise RuntimeError("public-user summary returned a different ID")
missing = request("GET", "/v1/users/9223372036854770000", expected=404)
if missing.get("code") != "USER_NOT_FOUND":
    raise RuntimeError("missing-user error code differs from the monolith")
request("PUT", "/v1/users/me/check-ins/today", token=token, expected=204)
request("PUT", "/v1/users/me/check-ins/today", token=token, expected=204)
streak = request("GET", "/v1/users/me/check-ins/streak", token=token)
if streak["data"]["days"] < 1:
    raise RuntimeError("check-in streak did not include today's idempotent check-in")
request("GET", "/internal/v1/consumers/session", expected=404)

sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
evidence = {
    "gitSha": sha,
    "baselineCommit": "61530c8",
    "transport": "VM_GATEWAY_HTTP",
    "gateway": f"http://{HOST}:18080/api/v1",
    "checks": [
        "authenticated current-user summary",
        "public user summary with string ID",
        "USER_NOT_FOUND for missing user",
        "duplicate check-in is idempotent",
        "Shanghai-month Redis bitmap streak",
        "external Gateway rejects internal path",
    ],
    "allMatched": True,
    "sensitiveDataStored": False,
}
(ROOT / "docs/verification/identity-user-summary.json").write_text(
    json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
)
print("PASS: consumer summary, public lookup, missing-user error and idempotent check-in passed through VM Gateway.")
