#!/usr/bin/env bash
# Drill 3: fill scan.jobs. Expect: backlog drains, a malformed job lands in scan.dead (and is cleaned up here),
# a real scan queued behind the backlog still succeeds, the API stays healthy throughout.
. "$(dirname "$0")/lib.sh"
N="${1:-1000}"
src=$(ls scan/archives/mfts/papermark/*.tar.gz | head -1)
repo=$(sql "select id from repositories where owner='mfts' and name='papermark'")
[ -n "$repo" ] || fail "no mfts/papermark repository in the dev DB"
sha=$(printf '%s' "drill-$(date +%s%N)" | sha1sum | cut -d' ' -f1)
cp "$src" "scan/archives/mfts/papermark/$sha.tar.gz"
trap 'rm -f "scan/archives/mfts/papermark/$sha.tar.gz"; sql "delete from scans where repository_id='"'$repo'"' and commit_sha='"'$sha'"'" >/dev/null' EXIT
docker compose --profile app up -d scan >/dev/null
dead_before=$(qdepth scan.dead)
# Stop the worker so the backlog really builds up, then publish.
docker compose stop scan >/dev/null
for i in $(seq "$N"); do publish job "$(cat /proc/sys/kernel/random/uuid)"; done
publish job "not-a-scan-id"
scan=$(sql "insert into scans(repository_id, commit_sha) values ('$repo','$sha') returning id")
publish job "$scan"
wait_for "queue to show $N jobs (stats lag a few seconds)" 30 "[ \"\$(qdepth scan.jobs)\" -ge $N ]" || fail "queue holds $(qdepth scan.jobs), expected at least $N"
echo "queue depth with worker stopped: $(qdepth scan.jobs)"
curl -fsS http://localhost:8081/api/actuator/health >/dev/null 2>&1 || curl -fsS -o /dev/null -w '' http://localhost:8081/ || fail "web not answering with a full queue"
docker compose --profile app up -d scan >/dev/null
wait_for "backlog to drain" 300 '[ "$(qdepth scan.jobs)" = 0 ]' || fail "queue still $(qdepth scan.jobs)"
wait_for "real scan to finish" 180 "[ \"\$(sql \"select status from scans where id='$scan'\")\" = succeeded ]" || fail "real scan: $(sql "select status,error from scans where id='$scan'")"
dead_after=$(qdepth scan.dead)
[ $((dead_after-dead_before)) = 1 ] || fail "expected 1 new dead job (malformed), got $((dead_after-dead_before))"
# Remove the malformed message we planted.
curl -fsS -u "$RMQ_USER:$RMQ_PASS" -H 'content-type: application/json' -d '{"count":1,"ackmode":"ack_requeue_false","encoding":"auto"}' \
  "http://localhost:15672/api/queues/%2F/scan.dead/get" >/dev/null
pass "fill-queue: $N backlog drained, malformed job dead-lettered, real scan succeeded"
