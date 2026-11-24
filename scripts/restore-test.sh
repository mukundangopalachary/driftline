#!/usr/bin/env bash
# Restore test: take a dump (new one, or the file given), restore it into a scratch database,
# compare per-table row counts with the live database, drop the scratch database.
# Exit 0 only if every table matches. Usage: scripts/restore-test.sh [dumpfile]
set -euo pipefail
cd "$(dirname "$0")/.."
dump="${1:-$(scripts/backup-postgres.sh)}"
scratch="restore_test_$$"
psql_() { docker compose exec -T postgres sh -c "psql -U \"\$POSTGRES_USER\" -qtA -d $1"; }
counts() { # db -> "table count" lines
  local db=$1 tables
  tables=$(echo "select tablename from pg_tables where schemaname='public' order by 1" | psql_ "$db")
  for t in $tables; do echo "$t $(echo "select count(*) from \"$t\"" | psql_ "$db")"; done
}
cleanup() { echo "drop database if exists $scratch" | psql_ postgres >/dev/null || true; }
trap cleanup EXIT
echo "create database $scratch" | psql_ postgres >/dev/null
docker compose exec -T postgres sh -c "pg_restore -U \"\$POSTGRES_USER\" -d $scratch --no-owner --exit-on-error" < "$dump"
live=$(counts '"$POSTGRES_DB"')
restored=$(counts "$scratch")
if [ "$live" == "$restored" ] && [ -n "$live" ]; then
  echo "restore OK: $(echo "$live" | wc -l) tables match ($dump)"
else
  echo "restore MISMATCH" >&2; diff <(echo "$live") <(echo "$restored") >&2 || true; exit 1
fi
