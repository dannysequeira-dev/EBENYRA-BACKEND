#!/bin/sh
# Smoke and restore drill of player-account (S03) in a running sandbox. Called by check-images.sh.
# No deployed path lets a person join or command S03 yet (the gateway comes in C5), so the owner of the database writes
# a synthetic account. It shows that no workload takes a route of a person, that the service reaches no financial
# cluster, and that a logical dump, drop and restore is followed by a closed service until the epoch is raised, and then
# by a new write under the runtime role, with the restored account on hold. The commands themselves are covered by
# tests/identity-e2e, not here. Usage: sh scripts/player-account-smoke.sh <compose project>
#
# This proves the logical procedure on synthetic data. It claims no point-in-time recovery or RPO/RTO (gate G6).
set -eu
cd "$(git rev-parse --show-toplevel)"
project=${1:?compose project name}
export MSYS_NO_PATHCONV=1
compose() {
  if [ -f .artifacts/recovery/public/recovery.env ]; then
    docker compose -p "$project" --env-file .artifacts/recovery/public/recovery.env -f deploy/compose.sandbox.yaml "$@"
  else
    docker compose -p "$project" -f deploy/compose.sandbox.yaml "$@"
  fi
}
fail() { echo "PLAYER ACCOUNT SMOKE FAILURE: $*" >&2; exit 1; }
pass() { echo "ok - $*"; }

TENANT=00000000-0000-4000-8000-000000000001
BOOK=00000000-0000-4000-8000-000000000002
REALM=00000000-0000-4000-8000-0000000000f0
SUBJECT=00000000-0000-4000-8000-0000000000a1
ACCOUNT=00000000-0000-4000-8000-0000000000c1
EDGE=synthetic-sandbox-player-account-edge-token
IDENTITY=synthetic-sandbox-identity-player-account-token
API=http://127.0.0.1:8080/internal/v1/player-accounts
LOOKUP="/lookup?tenantId=$TENANT&bookId=$BOOK&subjectId=$SUBJECT"
DB=db_player_account

call() {
  compose exec -T player-account sh -c 'wget -S -q -O - "$@" 2>&1 || :' call "$@" | tr -d '\r'
}
# $1 status, $2 token, $3 path, then the options of wget
expect() {
  status=$1 token=$2 path=$3
  shift 3
  answer=$(call --header "Authorization: Bearer $token" "$@" "$API$path")
  echo "$answer" | grep -q " $status" || fail "$path answered other than $status: $answer"
}
psql_admin() {
  database=$1
  shift
  compose exec -T catalog-postgres psql -U catalog_admin -d "$database" -v ON_ERROR_STOP=1 -At "$@" | tr -d '\r'
}

call "$API/me" | grep -q ' 401' || fail "an unauthenticated call was not refused"
JOIN='{"idempotencyKey":"smoke-join","acceptTerms":true,"termsVersion":"sandbox-1"}'
# The delegating caller has no permission of its own: without a context it is not authenticated.
expect 401 "$EDGE" /me --header "Content-Type: application/json" --post-data "$JOIN"
expect 403 "$IDENTITY" /me --header "Content-Type: application/json" --post-data "$JOIN"
pass "no workload takes a route of a person"

for host in postgres control-postgres; do
  if compose exec -T player-account getent hosts "$host" >/dev/null 2>&1; then
    fail "player-account resolves $host"
  fi
done
allowed=$(psql_admin postgres -c "SELECT has_database_privilege('player_account_app', 'db_identity', 'CONNECT')")
[ "$allowed" = f ] || fail "player_account_app can reach db_identity"
pass "player-account reaches no financial or control cluster and no other database"

epoch=$(psql_admin "$DB" -c "SELECT epoch FROM security_epoch")
psql_admin "$DB" -c "SET ROLE player_account_owner" \
  -c "INSERT INTO player_account (id, tenant_id, book_id, realm_id, subject_id, number, state, version, \
    opened_epoch, opened_at) VALUES ('$ACCOUNT', '$TENANT', '$BOOK', '$REALM', '$SUBJECT', 1001, 'OPEN', 1, \
    $epoch, now())" >/dev/null
expect 200 "$IDENTITY" "$LOOKUP"
echo "$answer" | grep -q "$ACCOUNT" || fail "the account was not found: $answer"

fingerprint() {
  for table in $(psql_admin "$DB" -c "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY 1"); do
    psql_admin "$DB" -c "SELECT '$table', count(*), coalesce(md5(string_agg(t::text, ',' ORDER BY t::text)), '') FROM $table t"
  done
}
compose stop --timeout 30 player-account >/dev/null 2>&1
before=$(fingerprint)
# Row-level security is on: the backup role dumps with it enabled and its policy shows it every row.
compose exec -T catalog-postgres pg_dump -U player_account_backup --enable-row-security --format=custom \
  --file="/tmp/$DB.dump" "$DB"
psql_admin postgres -c "DROP DATABASE $DB WITH (FORCE)" >/dev/null
psql_admin postgres -c "CREATE DATABASE $DB OWNER player_account_owner" >/dev/null
psql_admin postgres -c "REVOKE CONNECT, TEMPORARY ON DATABASE $DB FROM PUBLIC" \
  -c "GRANT CONNECT ON DATABASE $DB TO player_account_app, player_account_backup, player_account_ro" >/dev/null
compose exec -T catalog-postgres pg_restore -U catalog_admin --exit-on-error --dbname="$DB" "/tmp/$DB.dump"
compose exec -T catalog-postgres rm -f "/tmp/$DB.dump"
[ "$before" = "$(fingerprint)" ] || fail "$DB differs after restore"

# The restore procedure: the floor is raised first, so that the restored epoch keeps the service closed.
stored=$(psql_admin "$DB" -c "SELECT epoch FROM security_epoch")
EBENYRA_PLAYERS_EPOCH_FLOOR=$((stored + 1))
export EBENYRA_PLAYERS_EPOCH_FLOOR
compose up --detach --no-deps --wait --wait-timeout 120 player-account >/dev/null 2>&1 || fail "no restart"
expect 503 "$IDENTITY" "$LOOKUP"
psql_admin "$DB" -c "SET ROLE player_account_owner" \
  -c "UPDATE security_epoch SET epoch = $EBENYRA_PLAYERS_EPOCH_FLOOR" >/dev/null
expect 200 "$IDENTITY" "$LOOKUP"
[ "$(psql_admin "$DB" -c "SELECT opened_epoch FROM account_head")" = "$EBENYRA_PLAYERS_EPOCH_FLOOR" ] \
  || fail "the new epoch was not opened"
held=$(psql_admin "$DB" -c "SELECT count(*) FROM player_account a, security_epoch e WHERE a.opened_epoch < e.epoch \
  AND NOT EXISTS (SELECT 1 FROM recovery_release r WHERE r.tenant_id = a.tenant_id AND r.book_id = a.book_id \
    AND r.epoch = e.epoch)")
[ "$held" -ge 1 ] || fail "the restored account is not on hold"
pass "restored, closed below the raised floor, then open with a new write under the runtime role and the account held"
