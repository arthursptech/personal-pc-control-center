#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")"
install -m 0755 backup.sh /usr/local/sbin/pc-center-backup
cat > /etc/systemd/system/pc-center-backup.service <<'UNIT'
[Unit]
Description=PC Control Center database backup
After=docker.service pc-control-center.service
Requires=docker.service
StartLimitIntervalSec=1h
StartLimitBurst=4
[Service]
Type=oneshot
ExecStart=/usr/local/sbin/pc-center-backup
Restart=on-failure
RestartSec=5min
Nice=10
TimeoutStartSec=2h
UNIT
cat > /etc/systemd/system/pc-center-backup.timer <<'UNIT'
[Unit]
Description=Daily PC Control Center database backup
[Timer]
OnCalendar=*-*-* 04:00:00 UTC
Persistent=true
[Install]
WantedBy=timers.target
UNIT
systemctl daemon-reload
systemctl enable --now pc-center-backup.timer
systemctl start pc-center-backup.service
