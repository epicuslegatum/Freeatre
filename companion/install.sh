#!/bin/bash
# Installs or updates the Freeatre companion. Run with sudo.
#
# It runs as three systemd units, all started with the server:
#   freeatre-front    the page and sign-in, on the network
#   freeatre-worker   everything else, restarted if it crashes or stops answering
#   freeatre-restart  restarts the worker when the front asks, so the front needs no special rights
set -euo pipefail

if [[ $EUID -ne 0 ]]; then
  echo "Run this with sudo" >&2
  exit 1
fi

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
settings=/etc/freeatre-companion.env
target=/opt/freeatre-companion

ask_address() {
  local answer
  while true; do
    read -rp "$1 [$2]: " answer
    answer=${answer:-$3}
    if [[ -z $answer || $answer =~ ^https?://[A-Za-z0-9._~:/%-]+$ ]]; then
      echo "$answer"
      return
    fi
    echo "That should look like http://localhost:8989" >&2
  done
}

ask_key() {
  local answer
  while true; do
    # Not shown while typing or pasting
    read -rsp "$1 API key (Settings > General): " answer
    echo >&2
    if [[ $answer =~ ^[A-Za-z0-9]+$ ]]; then
      echo "$answer"
      return
    fi
    echo "Keys are only letters and numbers" >&2
  done
}

if [[ ! -f $settings ]]; then
  jellyfin=$(ask_address "Jellyfin address" "http://localhost:8096" "http://localhost:8096")
  sonarr=$(ask_address "Sonarr address, such as http://localhost:8989" "leave blank to skip" "")
  sonarr_key=
  [[ -z $sonarr ]] || sonarr_key=$(ask_key Sonarr)
  radarr=$(ask_address "Radarr address, such as http://localhost:7878" "leave blank to skip" "")
  radarr_key=
  [[ -z $radarr ]] || radarr_key=$(ask_key Radarr)
  (
    umask 077
    cat > "$settings" <<SETTINGS
JELLYFIN_URL=$jellyfin
SONARR_URL=$sonarr
SONARR_KEY=$sonarr_key
RADARR_URL=$radarr
RADARR_KEY=$radarr_key
SETTINGS
  )
fi
chmod 600 "$settings"

# Added after the others, so ask anyone who installed before then too
if ! grep -q '^TMDB_KEY=.' "$settings"; then
  echo "A free TMDB key lets it find text-free posters. Get one at https://www.themoviedb.org/settings/api"
  while true; do
    read -rsp "TMDB API key (leave blank to skip for now): " tmdb_key
    echo
    [[ $tmdb_key =~ ^[A-Za-z0-9._-]*$ ]] && break
    echo "Keys are only letters, numbers, dots, dashes and underscores" >&2
  done
  if [[ -n $tmdb_key ]]; then
    sed -i '/^TMDB_KEY=/d' "$settings"
    # In case the last line has no line break
    [[ -z $(tail -c1 "$settings") ]] || echo >> "$settings"
    echo "TMDB_KEY=$tmdb_key" >> "$settings"
  fi
fi

id freeatre &> /dev/null || useradd --system --no-create-home --shell /usr/sbin/nologin freeatre

install -d "$target/web"
install -m 644 "$here"/{art,common,front,lists,look,wanted,worker}.py "$target/"
install -m 644 "$here"/web/* "$target/web/"

sandbox="User=freeatre
Environment=PYTHONDONTWRITEBYTECODE=1
Restart=always
RestartSec=3
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
NoNewPrivileges=yes"

cat > /etc/systemd/system/freeatre-front.service <<UNIT
[Unit]
Description=Freeatre companion: page and sign-in
After=network.target
# Keep trying however often it fails
StartLimitIntervalSec=0

[Service]
EnvironmentFile=$settings
UnsetEnvironment=SONARR_KEY RADARR_KEY TMDB_KEY
ExecStart=/usr/bin/python3 $target/front.py --restart-file /run/freeatre/restart
RuntimeDirectory=freeatre
$sandbox

[Install]
WantedBy=multi-user.target
UNIT

cat > /etc/systemd/system/freeatre-worker.service <<UNIT
[Unit]
Description=Freeatre companion: worker
After=network.target
StartLimitIntervalSec=0

[Service]
Type=notify
EnvironmentFile=$settings
ExecStart=/usr/bin/python3 $target/worker.py
StateDirectory=freeatre-companion
WatchdogSec=90
TimeoutStopSec=10
$sandbox

[Install]
WantedBy=multi-user.target
UNIT

cat > /etc/systemd/system/freeatre-restart.path <<UNIT
[Unit]
Description=Restart the Freeatre companion when asked

[Path]
PathExists=/run/freeatre/restart

[Install]
WantedBy=multi-user.target
UNIT

cat > /etc/systemd/system/freeatre-restart.service <<UNIT
[Unit]
Description=Restart the Freeatre companion
StartLimitIntervalSec=0

[Service]
Type=oneshot
ExecStart=/usr/bin/rm -f /run/freeatre/restart
ExecStart=/usr/bin/systemctl restart --no-block freeatre-worker.service
UNIT

systemctl daemon-reload
systemctl enable --quiet freeatre-front.service freeatre-worker.service freeatre-restart.path
systemctl restart freeatre-front.service freeatre-worker.service freeatre-restart.path
sleep 2
for unit in freeatre-front.service freeatre-worker.service freeatre-restart.path; do
  systemctl is-active --quiet "$unit" || {
    echo "$unit didn't start:" >&2
    journalctl -u "$unit" -n 20 --no-pager >&2
    exit 1
  }
done

echo
echo "Running, and will start with the server. Open http://$(hostname -I | cut -d' ' -f1):8765"
echo "Settings are in $settings. Run this script again after changing them."
