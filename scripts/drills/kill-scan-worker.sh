#!/usr/bin/env bash
# Drill 1: kill the scan worker mid-job. Expect: job redelivered, scan finishes once, no duplicate rows, queues drain.
. "$(dirname "$0")/lib.sh"
src=$(ls scan/archives/mfts/papermark/*.tar.gz | head -1)
repo=$(sql "select id from repositories where owner='mfts' and name='papermark'")
[ -n "$repo" ] || fail "no mfts/papermark repository in the dev DB"
sha=$(printf '%s' "drill-$(date +%s%N)" | sha1sum | cut -d' ' -f1)
cp "$src" "scan/archives/mfts/papermark/$sha.tar.gz"
trap 'rm -f "scan/archives/mfts/papermark/$sha.tar.gz"; sql "delete from scans where repository_id='"'$repo'"' and commit_sha='"'$sha'"'" >/dev/null' EXIT
docker compose --profile app up -d scan >/dev/null
scan=$(sql "insert into scans(repository_id, commit_sha) values ('$repo','$sha') returning id")
publish job "$scan"
wait_for "scan to start" 60 "[ \"\$(sql \"select status from scans where id='$scan'\")\" = running ]"
docker compose kill scan >/dev/null
echo "killed worker while scan $scan was running"
[ "$(sql "select status from scans where id='$scan'")" = running ] || fail "scan finished before the kill; drill did not exercise a crash"
docker compose --profile app up -d scan >/dev/null
wait_for "scan to finish" 180 "[ \"\$(sql \"select status from scans where id='$scan'\")\" = succeeded ]" || fail "scan did not finish: $(sql "select status,attempts,error from scans where id='$scan'")"
attempts=$(sql "select attempts from scans where id='$scan'")
rows=$(sql "select count(*) from scans where repository_id='$repo' and commit_sha='$sha'")
usages=$(sql "select count(*) from found_usage where scan_id='$scan'")
wait_for "queues to drain" 30 '[ "$(qdepth scan.jobs)" = 0 ]'
[ "$rows" = 1 ] || fail "expected 1 scan row, got $rows"
[ "$attempts" -ge 2 ] || fail "expected a second attempt, got $attempts"
[ "$usages" -gt 0 ] || fail "no found_usage saved"
[ "$(qdepth scan.dead)" = 0 ] || fail "scan.dead not empty"
pass "kill-scan-worker: redelivered, attempts=$attempts, found_usage=$usages, one scan row, queues empty"
