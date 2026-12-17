#!/usr/bin/env bash
set -euo pipefail
umask 077
store=/var/backups/pc-control-center
install -d -m 0700 "$store"
exec 9>"$store/.lock"
flock -n 9 || exit 0
container=pc-control-center-control-center-db-1
tmp=$(mktemp "$store/.database.XXXXXXXX")
trap 'rm -f "$tmp"' EXIT
docker exec "$container" pg_dump -U control_center -d control_center -Fc -Z 6 --no-owner --no-acl > "$tmp"
# Read and decompress all archive blocks before publishing the snapshot.
docker exec -i "$container" pg_restore -f /dev/null < "$tmp"
file="$store/center-$(date -u +%Y%m%dT%H%M%SZ).dump"
mv "$tmp" "$file"
echo "Verified archive: $file"
# Keep the seven most recent successful snapshots, even after a long outage.
mapfile -t old < <(find "$store" -maxdepth 1 -name 'center-*.dump' -type f | sort -r | tail -n +8)
for path in "${old[@]}"; do rm -- "$path"; done
