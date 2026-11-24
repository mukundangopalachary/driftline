#!/usr/bin/env bash
# Dump the dev Postgres (custom format) into backups/ (git-ignored). Usage: scripts/backup-postgres.sh [outfile]
set -euo pipefail
cd "$(dirname "$0")/.."
out="${1:-backups/driftline-$(date -u +%Y%m%dT%H%M%SZ).dump}"
mkdir -p "$(dirname "$out")"
docker compose exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' > "$out"
[ -s "$out" ] || { echo "empty dump" >&2; rm -f "$out"; exit 1; }
echo "$out"
