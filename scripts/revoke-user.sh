#!/usr/bin/env bash
# Operator tool: sign out one user everywhere (suspected compromise). Same effect as the API's revokeAllForUser:
# sets the access-token cutoff in Redis (tokens issued before now are rejected) and deletes the user's refresh tokens
# from Postgres and the Redis cache. Works on the dev Compose stack. Does not delete the account.
# Usage: scripts/revoke-user.sh GITHUB_LOGIN   (no argument: list logins)
set -euo pipefail
cd "$(dirname "$0")/.."
psql_() { docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -qtA'; }
if [ $# -lt 1 ]; then
  echo "select github_login from users order by created_at" | psql_
  exit 0
fi
login="$1"
[[ "$login" =~ ^[A-Za-z0-9-]{1,39}$ ]] || { echo "not a GitHub login: $login" >&2; exit 1; }
id=$(echo "select id from users where github_login = '$login'" | psql_)
[ -n "$id" ] || { echo "no such user: $login" >&2; exit 1; }
hashes=$(echo "select token_hash from refresh_tokens where user_id = '$id'" | psql_)
echo "delete from refresh_tokens where user_id = '$id'" | psql_ >/dev/null
redis_() { docker compose exec -T redis redis-cli "$@"; }
for h in $hashes; do redis_ del "refresh:$h" >/dev/null; done
# TTL: access-ttl (1d) + 5 min, as in RevocationService. Raise it if access-ttl is raised.
redis_ set "jwt:revoked-before:$id" "$(date +%s)" EX 87900 >/dev/null
echo "signed out $login ($id): $(echo "$hashes" | grep -c . || true) refresh tokens deleted, access tokens revoked"
