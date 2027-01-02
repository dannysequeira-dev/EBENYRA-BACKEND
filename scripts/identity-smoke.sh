#!/bin/sh
# Smoke and restore drill of identity (S02) in a running sandbox. Called by check-images.sh.
# No deployed path creates a staff subject yet, so the owner of the database writes a synthetic subject and session. The
# drill shows that a session ended after the backup does not work after the restore, that nothing else of before works
# either, that the service is closed below the raised floor, and a new write under the runtime role afterwards.
# Usage: sh scripts/identity-smoke.sh <compose project>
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
fail() { echo "IDENTITY SMOKE FAILURE: $*" >&2; exit 1; }
pass() { echo "ok - $*"; }

TOKEN=synthetic-sandbox-identity-edge-token
API=http://127.0.0.1:8080/internal/v1/identity
DB=db_identity
REALM=00000000-0000-4000-8000-0000000000f0
SUBJECT=00000000-0000-4000-8000-0000000000a1
KEPT=synthetic-smoke-session-kept
ENDED=synthetic-smoke-session-ended

call() {
  compose exec -T identity sh -c 'wget -S -q -O - "$@" 2>&1 || :' call "$@" | tr -d '\r'
}
# $1 path, $2 body
send() {
  call --header "Authorization: Bearer $TOKEN" --header "Content-Type: application/json" --post-data "$2" "$API$1"
}
expect() {
  answer=$(send "$2" "$3")
  echo "$answer" | grep -q " $1" || fail "$2 answered other than $1: $answer"
}
psql_admin() {
  database=$1
  shift
  compose exec -T catalog-postgres psql -U catalog_admin -d "$database" -v ON_ERROR_STOP=1 -At "$@" | tr -d '\r'
}
session() {
  digest=$(printf '%s' "$2" | sha256sum | cut -d' ' -f1)
  psql_admin "$DB" -c "SET ROLE identity_owner" -c "INSERT INTO session (id, handle_digest, subject_id, realm_id, \
assurance, authenticated_at, created_at, last_activity_at, idle_seconds, expires_at, epoch) SELECT '$1', '$digest', \
'$SUBJECT', '$REALM', 'L2', now(), now(), now(), 900, now() + interval '8 hours', epoch FROM security_epoch" >/dev/null
}

call "$API/status" | grep -q ' 401' || fail "an unauthenticated call was not refused"
expect 503 /registrations '{"email":"smoke@synthetic.test","source":"192.0.2.1"}'
pass "unauthenticated calls are refused and, without a mail service, registration is refused"

for host in postgres control-postgres; do
  if compose exec -T identity getent hosts "$host" >/dev/null 2>&1; then
    fail "identity resolves $host"
  fi
done
allowed=$(psql_admin postgres -c "SELECT has_database_privilege('identity_app', 'db_tenancy_policy', 'CONNECT')")
[ "$allowed" = f ] || fail "identity_app can reach db_tenancy_policy"
pass "identity reaches no financial or control cluster and no other database"

psql_admin "$DB" -c "SET ROLE identity_owner" \
  -c "INSERT INTO subject VALUES ('$SUBJECT', '$REALM', 'ACTIVE', 1, 1, now(), NULL)" \
  -c "INSERT INTO login_name VALUES ('$SUBJECT', '$REALM', 'smoke@synthetic.test', now())" >/dev/null
session 00000000-0000-4000-8000-0000000000b1 "$KEPT"
session 00000000-0000-4000-8000-0000000000b2 "$ENDED"
expect 200 /sessions/current "{\"handle\":\"$KEPT\"}"
expect 200 /sessions/current "{\"handle\":\"$ENDED\"}"

fingerprint() {
  for table in $(psql_admin "$DB" -c "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY 1"); do
    psql_admin "$DB" -c "SELECT '$table', count(*), coalesce(md5(string_agg(t::text, ',' ORDER BY t::text)), '') FROM $table t"
  done
}
compose stop --timeout 30 identity >/dev/null 2>&1
before=$(fingerprint)
compose exec -T catalog-postgres pg_dump -U identity_backup --format=custom --file="/tmp/$DB.dump" "$DB"
compose up --detach --no-deps --wait --wait-timeout 120 identity >/dev/null 2>&1 || fail "no restart"
# After the backup the person signs out: the restore will lose that.
expect 200 /sessions/sign-out "{\"handle\":\"$ENDED\"}"
expect 403 /sessions/current "{\"handle\":\"$ENDED\"}"
# The import of the new epoch waits unless the copy of S01 reaches the backup: S01 has to have read up to here.
head=$(psql_admin "$DB" -c "SELECT fact_position FROM identity_head")
tries=0
until [ "$(psql_admin db_tenancy_policy -c "SELECT count(*) FROM identity_witness \
  WHERE facts_position >= $head AND number > 0 AND copied_at IS NOT NULL")" = 1 ]; do
  tries=$((tries + 1))
  [ "$tries" -lt 30 ] || fail "S01 did not copy the facts of identity"
  sleep 2
done
# S03 holds player security too, and the import waits for both.
tries=0
until [ "$(psql_admin db_player_account -c "SELECT count(*) FROM identity_witness \
  WHERE facts_position >= $head AND number > 0 AND copied_at IS NOT NULL")" = 1 ]; do
  tries=$((tries + 1))
  [ "$tries" -lt 30 ] || fail "S03 did not copy the facts of identity"
  sleep 2
done
compose stop --timeout 30 identity >/dev/null 2>&1
psql_admin postgres -c "DROP DATABASE $DB WITH (FORCE)" >/dev/null
psql_admin postgres -c "CREATE DATABASE $DB OWNER identity_owner" >/dev/null
psql_admin postgres -c "REVOKE CONNECT, TEMPORARY ON DATABASE $DB FROM PUBLIC" \
  -c "GRANT CONNECT ON DATABASE $DB TO identity_app, identity_backup, identity_ro" >/dev/null
compose exec -T catalog-postgres pg_restore -U catalog_admin --exit-on-error --dbname="$DB" "/tmp/$DB.dump"
compose exec -T catalog-postgres rm -f "/tmp/$DB.dump"
[ "$before" = "$(fingerprint)" ] || fail "$DB differs after restore"

# The restore procedure: the floor is raised first, so that the restored epoch keeps the service closed.
stored=$(psql_admin "$DB" -c "SELECT epoch FROM security_epoch")
EBENYRA_IDENTITY_EPOCH_FLOOR=$((stored + 1))
export EBENYRA_IDENTITY_EPOCH_FLOOR
compose up --detach --no-deps --wait --wait-timeout 120 identity >/dev/null 2>&1 || fail "no restart"
expect 503 /sessions/current "{\"handle\":\"$ENDED\"}"
psql_admin "$DB" -c "SET ROLE identity_owner" -c "UPDATE security_epoch SET epoch = $EBENYRA_IDENTITY_EPOCH_FLOOR" \
  >/dev/null
# The new epoch admits nothing until what S01 and S03 hold is imported (C3 clarification 15); it runs on its own.
tries=0
until send /sessions/current "{\"handle\":\"$ENDED\"}" | grep -q " 403"; do
  tries=$((tries + 1))
  [ "$tries" -lt 30 ] || fail "the import from S01 and S03 did not complete"
  sleep 2
done
expect 403 /sessions/current "{\"handle\":\"$KEPT\"}"
pass "no session of the backup works after the restore, the one signed out after it included"
[ "$(psql_admin "$DB" -c "SELECT state FROM subject WHERE id = '$SUBJECT'")" = RECOVERY_HOLD ] \
  || fail "the restored subject is not held"
[ "$(psql_admin "$DB" -c "SELECT opened_epoch FROM identity_head")" = "$EBENYRA_IDENTITY_EPOCH_FLOOR" ] \
  || fail "the new epoch was not opened"
session 00000000-0000-4000-8000-0000000000b3 synthetic-smoke-session-new
psql_admin "$DB" -c "SET ROLE identity_owner" -c "UPDATE subject SET state = 'ACTIVE' WHERE id = '$SUBJECT'" >/dev/null
expect 200 /sessions/sign-out '{"handle":"synthetic-smoke-session-new"}'
pass "restored, closed below the raised floor, then open with a new write under the runtime role"
