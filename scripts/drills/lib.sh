# Shared helpers for failure drills (docs/drills.md). Source it; run drills from the repo root with the app profile up.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."
[ -f .env ] && set -a && . ./.env && set +a
RMQ_USER="${RABBITMQ_USER:-driftline}"; RMQ_PASS="${RABBITMQ_PASSWORD:-driftline_dev}"
sql() { docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -qtA' <<<"$1"; }
rmq() { curl -fsS -u "$RMQ_USER:$RMQ_PASS" "http://localhost:15672/api/$1"; }
publish() { # routing key, body
  curl -fsS -u "$RMQ_USER:$RMQ_PASS" -H 'content-type: application/json' \
    -d "{\"properties\":{},\"routing_key\":\"$1\",\"payload\":\"$2\",\"payload_encoding\":\"string\"}" \
    "http://localhost:15672/api/exchanges/%2F/driftline.scan/publish" >/dev/null
}
qdepth() { rmq "queues/%2F/$1" | python3 -c 'import json,sys; q=json.load(sys.stdin); print(q.get("messages",0))'; }
wait_for() { # description, timeout seconds, shell condition (re-evaluated each poll)
  local what=$1 t=$2 cond=$3; local end=$((SECONDS+t))
  until eval "$cond"; do [ $SECONDS -lt $end ] || { echo "FAIL: timed out waiting for $what" >&2; return 1; }; sleep 0.5; done
}
pass() { echo "PASS: $*"; }
fail() { echo "FAIL: $*" >&2; exit 1; }
