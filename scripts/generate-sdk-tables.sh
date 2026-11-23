#!/usr/bin/env bash
# Regenerate the scan service's SDK method tables (scan/src/main/resources/sdk/tables/) from pinned npm packages,
# and check each against the vendor spec the collector last stored, when the local database is running.
# research/sdk-endpoint-tables.md. Packages are downloaded and read as text, never installed or run.
set -euo pipefail

# vendor | npm package | version | collector source with the spec
PACKAGES=(
  "stripe|stripe|23.2.0|stripe-latest"
  "openai|openai|7.62.0|openai-openapi"
  "github|@octokit/plugin-rest-endpoint-methods|18.0.0|github-rest-2026-03-10"
  "gemini|@google/genai|3.6.1|gemini-v1beta"
)

cd "$(dirname "$0")/.."
OUT="$(pwd)/scan/src/main/resources/sdk/tables"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

for entry in "${PACKAGES[@]}"; do
  IFS='|' read -r vendor package version source <<< "$entry"
  mkdir -p "$work/$vendor"
  url="https://registry.npmjs.org/${package}/-/$(basename "$package")-${version}.tgz"
  curl -fsSL "$url" | tar -xz -C "$work/$vendor"
  spec=""
  if docker compose exec -T postgres true 2>/dev/null; then
    docker compose exec -T postgres psql -U "${POSTGRES_USER:-driftline}" -d "${POSTGRES_DB:-driftline}" -At -c \
      "select encode(ss.content_gzip, 'base64') from source_snapshots ss join sources s on s.id = ss.source_id
       where s.source_key = '$source' and ss.content_gzip is not null order by ss.fetched_at desc limit 1" \
      | base64 -d | gunzip > "$work/$vendor.spec.json" 2>/dev/null && spec="$work/$vendor.spec.json" || spec=""
  fi
  (cd scan && ./gradlew -q generateSdkTables --args="$vendor $work/$vendor/package $OUT $spec")
done
