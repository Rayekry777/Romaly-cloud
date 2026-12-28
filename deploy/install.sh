#!/usr/bin/env bash
# Ubuntu Server 24.04, run as the intended non-root Docker user.
set -euo pipefail
env_file=$(realpath -- "${1:?请指定环境配置路径}")
cd -- "$(dirname -- "$0")/.."
user=$(id -un)
[[ $EUID != 0 && "$user" =~ ^[a-z_][a-z0-9_-]*$ && "$HOME" == "/home/$user" ]]
[[ -f release.json && -f images.tar && -f "$env_file" ]]
[[ ! -e ~/roamly-cloud || -f ~/roamly-cloud/.roamly.json ]] || { echo '已有非托管目录，已停止'; exit 1; }
. /etc/os-release
[[ $ID == ubuntu && $VERSION_ID == 24.04 ]]
python3 - "$env_file" <<'PY'
from pathlib import Path
import hashlib,ipaddress,json,re,subprocess,sys
text=Path(sys.argv[1]).read_text()
match=re.search(r'(?m)^host:\s*([0-9.]+)\s*$',text)
if not match:raise SystemExit("host 请使用模板中的 IPv4 写法")
ip=str(ipaddress.IPv4Address(match[1]))
devices=json.loads(subprocess.check_output(["ip","-j","-4","addr"]))
if not any(a["local"]==ip for d in devices for a in d["addr_info"]):raise SystemExit("IP 不属于本机")
for name,expected in json.loads(Path("release.json").read_text())["files"].items():
    p=Path(name)
    if not p.resolve().is_relative_to(Path.cwd()):raise SystemExit("invalid path")
    with p.open("rb") as f:
        if hashlib.file_digest(f,"sha256").hexdigest()!=expected:raise SystemExit("校验失败 "+name)
PY
packages=(python3-yaml python3-requests python3-pymysql python3-cryptography python3-bcrypt curl)
if ! command -v docker >/dev/null; then
  packages+=(docker.io docker-compose-v2)
elif ! docker compose version >/dev/null; then
  echo '已安装 Docker，请先补齐匹配的 Compose 插件后重试'
  exit 1
fi
missing=()
for pkg in "${packages[@]}"; do
  if ! dpkg-query -W -f='${Status}' "$pkg" 2>/dev/null | grep -q 'install ok installed'; then
    missing+=("$pkg")
  fi
done
if ((${#missing[@]})); then
  sudo apt-get update
  sudo apt-get install -y "${missing[@]}"
fi
sudo systemctl enable --now docker
if ! id -nG "$user" | tr ' ' '\n' | grep -qx docker; then
  sudo usermod -aG docker "$user"
fi
sudo -H -u "$user" python3 -B deploy/roamlyctl apply --env "$env_file"
sudo tee /etc/systemd/system/roamly-cloud-watch.service >/dev/null <<EOF
[Unit]
Description=Roamly cloud container alerts
After=docker.service
[Service]
Type=oneshot
User=$user
UMask=0077
NoNewPrivileges=true
ExecStart=/usr/bin/python3 -IB $HOME/roamly-cloud/build/deploy/bootstrap/watch.py
EOF
sudo tee /etc/systemd/system/roamly-cloud-watch.timer >/dev/null <<'EOF'
[Unit]
Description=Roamly container inventory every 30 seconds
[Timer]
OnBootSec=90s
OnUnitActiveSec=30s
AccuracySec=3s
[Install]
WantedBy=timers.target
EOF
sudo systemctl daemon-reload
sudo systemctl enable --now roamly-cloud-watch.timer
echo '安装完成。管理员初始凭据仅保存在 ~/roamly-cloud/credentials/admin-<用户名>'
