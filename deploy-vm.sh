#!/usr/bin/env bash
# Run on a dedicated Ubuntu VM as the account owning this checkout.
set -euo pipefail
cd -- "$(dirname -- "$0")"
umask 022
source /etc/os-release
[[ $ID == ubuntu ]] || { echo 'Ubuntu required' >&2; exit 1; }

install_tailscale_repo() (
  set -e
  base=https://pkgs.tailscale.com/stable/ubuntu
  tmp=$(mktemp -d)
  trap 'rm -f "$tmp/key.gpg" "$tmp/tailscale.list"; rmdir "$tmp"' EXIT
  curl -fsSL "$base/$VERSION_CODENAME.noarmor.gpg" -o "$tmp/key.gpg"
  curl -fsSL "$base/$VERSION_CODENAME.tailscale-keyring.list" -o "$tmp/tailscale.list"
  sudo install -m 0644 "$tmp/key.gpg" /usr/share/keyrings/tailscale-archive-keyring.gpg
  sudo install -m 0644 "$tmp/tailscale.list" /etc/apt/sources.list.d/tailscale.list
)

# Repair an interrupted install before the first APT refresh.
if [[ -f /etc/apt/sources.list.d/tailscale.list ]] && ! command -v tailscale >/dev/null; then
  install_tailscale_repo
fi
sudo apt-get update
sudo apt-get install -y ca-certificates curl openssl python3
if ! sudo docker compose version >/dev/null 2>&1; then
  sudo install -d -m 0755 /etc/apt/keyrings
  curl -fsSL https://download.docker.com/linux/ubuntu/gpg | sudo tee /etc/apt/keyrings/docker.asc >/dev/null
  sudo chmod a+r /etc/apt/keyrings/docker.asc
  echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu $VERSION_CODENAME stable" | sudo tee /etc/apt/sources.list.d/docker.list >/dev/null
  sudo apt-get update
  sudo apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
fi
if ! command -v tailscale >/dev/null; then
  if [[ ! -f /etc/apt/sources.list.d/tailscale.list ]]; then
    install_tailscale_repo
    sudo apt-get update
  fi
  sudo apt-get install -y tailscale
fi
sudo systemctl enable --now docker tailscaled
if ! tailscale status >/dev/null; then
  sudo tailscale up --hostname=pc-control-vm
fi
ip=$(tailscale ip -4 | head -1)
[[ $ip =~ ^100\.[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo 'No Tailscale IPv4' >&2; exit 1; }
umask 077
if [[ ! -f .env ]]; then
  for var in CONTROL_CENTER_API_KEY POSTGRES_PASSWORD NTFY_TOPIC; do
    echo "$var=$(openssl rand -hex 32)"
  done > .env
fi
chmod 600 .env
sed -i '/^BIND_IP=/d' .env
printf '\nBIND_IP=%s\n' "$ip" >> .env
# Both Tailscale Serve and the encrypted snapshot use the actual MagicDNS name.
hostname=$(tailscale status --json | python3 -c 'import json,sys; print(json.load(sys.stdin)["Self"]["DNSName"].rstrip("."))')
[[ $hostname =~ ^[a-z0-9-]+[.][a-z0-9-]+[.]ts[.]net$ ]] || { echo 'Enable Tailscale MagicDNS before deployment' >&2; exit 1; }
sed -i '/^TAILSCALE_HOSTNAME=/d' .env
printf 'TAILSCALE_HOSTNAME=%s
' "$hostname" >> .env
compose=(sudo docker compose -f docker-compose.yml -f compose.https.yml)
"${compose[@]}" config -q
"${compose[@]}" up -d --build --wait
# Docker may start before tailscaled binds its address after a reboot.
# Reconcile the project once that address is available.
root=$(pwd -P)
[[ $root =~ ^/[a-zA-Z0-9_./-]+$ ]] || { echo 'Use a checkout path without spaces or special characters' >&2; exit 1; }
sudo tee /etc/systemd/system/pc-control-center.service >/dev/null <<UNIT
[Unit]
Description=Start PC Control Center on the private mesh
After=docker.service tailscaled.service network-online.target
Requires=docker.service tailscaled.service
StartLimitIntervalSec=0
[Service]
Type=oneshot
RemainAfterExit=yes
WorkingDirectory=$root
ExecStartPre=/usr/bin/tailscale status
ExecStart=/usr/bin/docker compose -f docker-compose.yml -f compose.https.yml up -d --no-build
Restart=on-failure
RestartSec=10
[Install]
WantedBy=multi-user.target
UNIT
sudo systemctl daemon-reload
sudo systemctl enable pc-control-center.service
sudo bash ops/install-backup.sh
printf 'Dashboard: http://%s:3000\nAPI: http://%s:8080\nntfy: http://%s:2586\nCredentials: %s/.env\n' "$ip" "$ip" "$ip" "$root"
