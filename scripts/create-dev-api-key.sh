#!/usr/bin/env bash
# Create a runtime API key for a project in the dev database (decisions/0034). Prints the key once: it is not stored.
# Usage: scripts/create-dev-api-key.sh PROJECT_ID [NAME]   (list ids: scripts/create-dev-api-key.sh)
set -euo pipefail
cd "$(dirname "$0")/.."
psql_() { docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -qtA'; }
if [ $# -lt 1 ]; then
  echo "select id || '  ' || name from projects order by created_at" | psql_
  exit 0
fi
project="$1"; name="${2:-dev}"
key="dlk_$(head -c 32 /dev/urandom | base64 | tr '+/' '-_' | tr -d '=\n')"
hash=$(printf '%s' "$key" | sha256sum | cut -d' ' -f1)
echo "insert into project_api_keys (project_id, name, key_prefix, key_hash) values ('$project', '$name', '${key:0:8}', '$hash')" | psql_ >/dev/null
echo "$key"
