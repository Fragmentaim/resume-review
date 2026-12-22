#!/usr/bin/env bash
set -euo pipefail
root=/var/lib/jianping
install -d -m 700 "$root"
install -d -m 700 -o 997 -g 997 "$root/bridge"
install -d -m 700 "$root/teams"
install -m 755 "$(dirname "$0")/launch-team.sh" /usr/local/sbin/jianping-launch
cat >/etc/systemd/system/jianping.slice <<'UNIT'
[Unit]
Description=Jianping Claude workspaces

[Slice]
MemoryHigh=2400M
MemoryMax=2600M
MemorySwapMax=2G
UNIT
cat >/etc/systemd/system/jianping-launch.socket <<'UNIT'
[Unit]
Description=Jianping workspace launcher
After=docker.service

[Socket]
ListenStream=/var/lib/jianping/bridge/launch.sock
Accept=yes
SocketUser=997
SocketMode=0600
RemoveOnStop=yes

[Install]
WantedBy=sockets.target
UNIT
cat >/etc/systemd/system/jianping-launch@.service <<'UNIT'
[Unit]
Description=Launch an isolated Jianping workspace
After=docker.service
Requires=docker.service

[Service]
ExecStart=/usr/local/sbin/jianping-launch
StandardInput=socket
StandardOutput=socket
StandardError=journal
RuntimeMaxSec=45
NoNewPrivileges=yes
ProtectSystem=strict
ReadWritePaths=/var/lib/jianping
PrivateTmp=yes
ProtectHome=yes
UNIT
install -m 644 "$(dirname "$0")/container-metrics.py" /usr/local/lib/jianping-container-metrics.py
cat >/etc/systemd/system/jianping-metrics.service <<'UNIT'
[Unit]
Description=Jianping container metrics

[Service]
Type=oneshot
User=admin
SupplementaryGroups=docker
ExecCondition=/bin/sh -c '/usr/bin/docker ps -q --filter name=^/jianping-collector$ --filter label=jianping.metrics=enabled | grep -q .'
ExecStart=/usr/bin/python3 /usr/local/lib/jianping-container-metrics.py
TimeoutStartSec=25
UNIT
cat >/etc/systemd/system/jianping-metrics.timer <<'UNIT'
[Unit]
Description=Collect Jianping container metrics every minute

[Timer]
OnActiveSec=30s
OnUnitActiveSec=60s
AccuracySec=5s

[Install]
WantedBy=timers.target
UNIT
systemctl daemon-reload
systemctl enable --now jianping-launch.socket jianping-metrics.timer
