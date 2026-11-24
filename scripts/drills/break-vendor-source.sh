#!/usr/bin/env bash
# Drill 2: break one vendor source (stripe-latest points at a dead address). Expect: that source goes failing,
# then broken after 3 checks; snapshots and changes are untouched; other sources stay ok; restoring the real
# URL brings it back to ok with the failure counter reset. Runs the collector locally (stops the Docker one).
. "$(dirname "$0")/lib.sh"
key=stripe-latest
tmp=$(mktemp -d)
sed "s#https://raw.githubusercontent.com/stripe/openapi/master/latest/openapi.spec3.json#http://127.0.0.1:9/dead.json#" collector/sources.yml > "$tmp/broken.yml"
grep -q 127.0.0.1:9 "$tmp/broken.yml" || fail "could not break $key in the scratch sources file"
trap 'rm -rf "$tmp"; docker compose --profile app up -d collector >/dev/null' EXIT
docker compose stop collector >/dev/null
data() { sql "select (select count(*) from source_snapshots), (select count(*) from api_changes), (select etag||last_content_sha256 from sources where source_key='$key'), (select string_agg(source_key||health, ',' order by source_key) from sources where source_key<>'$key' and active)"; }
state() { sql "select health||' '||consecutive_failures from sources where source_key='$key'"; }
before=$(data)
run() { (cd collector && SOURCES_FILE="$1" uv run python -m driftline_collector run-once --all 2>&1 | grep -E "^$key" || true); }
for n in 1 2 3; do run "$tmp/broken.yml"; s=$(state); echo "after check $n: $s"; done
[ "$s" = "broken 3" ] || fail "expected 'broken 3', got '$s'"
[ "$(data)" = "$before" ] || fail "data changed while the source was broken: before=[$before] after=[$(data)]"
run "$PWD/collector/sources.yml"
s=$(state); echo "after restoring URL: $s"
[ "$s" = "ok 0" ] || fail "expected 'ok 0' after restore, got '$s'"
[ "$(data)" = "$before" ] || fail "data changed after recovery: before=[$before] after=[$(data)]"
pass "break-vendor-source: failing -> broken after 3, nothing lost, other sources unaffected, recovered to ok"
