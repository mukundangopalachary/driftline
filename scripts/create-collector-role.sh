#!/usr/bin/env bash
# Create (or update the password of) the collector's Postgres role in the local compose database, and grant it
# access to the collector tables. Dev only. Production creates the role wherever the database runs (hosting is open).
# Why outside Flyway: a migration would have to carry the password, which would then sit in git
# (docs/design/collector-schema.md). Run after the API has applied its migrations. Safe to run again.
set -euo pipefail

cd "$(dirname "$0")/.."
[ -f .env ] || { echo ".env not found. Copy .env.example to .env first." >&2; exit 1; }

COLLECTOR_DB_PASSWORD="$(grep -E '^COLLECTOR_DB_PASSWORD=' .env | tail -1 | cut -d= -f2- || true)"
[ -n "$COLLECTOR_DB_PASSWORD" ] || { echo "Set COLLECTOR_DB_PASSWORD in .env first." >&2; exit 1; }
POSTGRES_USER="$(grep -E '^POSTGRES_USER=' .env | tail -1 | cut -d= -f2- || true)"
POSTGRES_DB="$(grep -E '^POSTGRES_DB=' .env | tail -1 | cut -d= -f2- || true)"

# The password goes in as a psql variable (:'pw'), so psql quotes it. It never appears in the process list.
docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -v pw="$COLLECTOR_DB_PASSWORD" \
  -U "${POSTGRES_USER:-driftline}" -d "${POSTGRES_DB:-driftline}" <<'SQL'
select format(
    case when exists (select 1 from pg_roles where rolname = 'driftline_collector')
         then 'alter role driftline_collector with login password %L'
         else 'create role driftline_collector with login password %L' end,
    :'pw') \gexec

do $$
begin
    if to_regclass('public.api_changes') is null then
        raise exception 'Collector tables are missing. Start the API once so Flyway applies its migrations, then run this again.';
    end if;
end
$$;

grant select on vendors to driftline_collector;
grant select, insert, update on sources, source_snapshots, llm_extractions, api_changes to driftline_collector;
grant select, insert on api_change_endpoints to driftline_collector;
SQL

echo "Role driftline_collector is ready."
