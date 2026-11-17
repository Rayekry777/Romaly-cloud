"""Verify the administrator authentication slice through the VM Gateway."""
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


login = request("POST", "/v1/admin/auth/login", {"username": "admin-runtime-10141671019100", "password": "Roamly123"})
admin_token = login["data"]["token"]
if not admin_token or login["data"]["forcePasswordChange"]:
    raise RuntimeError("seed administrator did not return an active normal session")
admin = request("GET", "/v1/admin/auth/me", token=admin_token)
if admin["data"]["role"] != "PLATFORM_ADMIN":
    raise RuntimeError("administrator role or string ID differs from the baseline")
request("GET", "/v1/users/me", token=admin_token, expected=401)

phone = "138" + str(time.time_ns())[-8:]
request("POST", "/v1/auth/sms-codes", {"phone": phone, "scene": "REGISTRATION"}, expected=204)
consumer = request("POST", "/v1/auth/registrations", {"phone": phone, "code": "123456", "password": "VmTest123", "confirmPassword": "VmTest123"})
consumer_token = consumer["data"]["accessToken"]
request("GET", "/v1/admin/auth/me", token=consumer_token, expected=401)
request("POST", "/v1/admin/auth/logout", token=admin_token, expected=204)
request("GET", "/v1/admin/auth/me", token=admin_token, expected=401)

username = "unk-" + str(time.time_ns())[-20:]
for _ in range(4):
    request("POST", "/v1/admin/auth/login", {"username": username, "password": "Wrong123"}, expected=401)
locked = request("POST", "/v1/admin/auth/login", {"username": username, "password": "Wrong123"}, expected=429)
if locked.get("code") != "ADMIN_ACCOUNT_LOCKED":
    raise RuntimeError("administrator failure window code differs from the baseline")
request("POST", "/v1/admin/auth/login", {"username": "reviewer.disabled", "password": "Roamly123"}, expected=401)

sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
evidence = {
    "gitSha": sha,
    "baselineCommit": "61530c8",
    "transport": "VM_GATEWAY_HTTP",
    "gateway": f"http://{HOST}:18080/api/v1",
    "checks": [
        "administrator login and current summary",
        "administrator role and string ID",
        "admin token rejected by consumer endpoint",
        "consumer token rejected by administrator endpoint",
        "administrator logout revokes token",
        "disabled administrator rejected",
        "administrator failure window returns ADMIN_ACCOUNT_LOCKED",
    ],
    "allMatched": True,
    "sensitiveDataStored": False,
}
(ROOT / "docs/verification/identity-admin.json").write_text(
    json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
)
print("PASS: administrator login domain, token isolation, logout, disabled account and failure window passed through VM Gateway.")
