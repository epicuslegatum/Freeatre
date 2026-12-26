#!/bin/bash
# Installs or updates the Freeatre companion as a service. Run with sudo.
set -euo pipefail

if [[ $EUID -ne 0 ]]; then
  echo "Run this with sudo" >&2
  exit 1
fi

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
settings=/etc/freeatre-companion.env

if [[ ! -f $settings ]]; then
  read -rp "Jellyfin address, as seen from this server [http://localhost:8096]: " url
  read -rp "Port for the companion [8765]: " port
  url=${url:-http://localhost:8096}
  port=${port:-8765}
  if [[ ! $url =~ ^https?://[^[:space:]\"\']+$ ]] || [[ ! $port =~ ^[0-9]+$ ]]; then
    echo "The address must start with http:// or https://, and the port must be a number" >&2
    exit 1
  fi
  printf 'JELLYFIN_URL=%s\nPORT=%s\n' "$url" "$port" > "$settings"
fi

install -d /opt/freeatre-companion/web
install -m 755 "$here/freeatre_companion.py" /opt/freeatre-companion/
install -m 644 "$here"/web/* /opt/freeatre-companion/web/

cat > /etc/systemd/system/freeatre-companion.service <<'UNIT'
[Unit]
Description=Freeatre companion
After=network-online.target
Wants=network-online.target

[Service]
EnvironmentFile=/etc/freeatre-companion.env
ExecStart=/usr/bin/python3 /opt/freeatre-companion/freeatre_companion.py --jellyfin ${JELLYFIN_URL} --port ${PORT}
Restart=on-failure
DynamicUser=yes
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
NoNewPrivileges=yes

[Install]
WantedBy=multi-user.target
UNIT

systemctl daemon-reload
systemctl enable --quiet freeatre-companion
systemctl restart freeatre-companion
sleep 1
systemctl is-active --quiet freeatre-companion || {
  journalctl -u freeatre-companion -n 20 --no-pager
  exit 1
}

port=$(sed -n 's/^PORT=//p' "$settings")
echo "Running. Open http://$(hostname -I | cut -d' ' -f1):$port"
echo "Settings are in $settings. Run this script again after changing them."
