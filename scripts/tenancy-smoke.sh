#!/bin/sh
# Smoke and restore drill of tenancy-policy (S01) in a running sandbox. Called by check-images.sh.
# No deployed path lets a person command S01 yet (the gateway comes in C5), so the owner of the database writes a
# synthetic organization. It shows that no workload takes a route of a person, that the service reaches no financial
# cluster, and that a logical dump, drop and restore is followed by a closed service until the epoch is raised, and then
# by a new write under the runtime role, with the fence that the backup held open blocked. The commands themselves are
# covered by tests/identity-e2e, not here. Usage: sh scripts/tenancy-smoke.sh <compose project>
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
fail() { echo "TENANCY SMOKE FAILURE: $*" >&2; exit 1; }
pass() { echo "ok - $*"; }

TENANT=00000000-0000-4000-8000-000000000001
BOOK=00000000-0000-4000-8000-000000000002
EDGE=synthetic-sandbox-api-gateway-token
DIRECTORY=synthetic-sandbox-identity-directory-token
API=http://127.0.0.1:8080/internal/v1/tenancy
DB=db_tenancy_policy

call() {
  compose exec -T tenancy-policy sh -c 'wget -S -q -O - "$@" 2>&1 || :' call "$@" | tr -d '\r'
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

call "$API/changes/$TENANT" | grep -q ' 401' || fail "an unauthenticated call was not refused"
NEW="{\"idempotencyKey\":\"smoke-tenant\",\"reason\":\"smoke\",\"tenantId\":\"$TENANT\",\"name\":\"Smoke\"}"
# The delegating caller has no permission of its own: without a context it is not authenticated.
expect 401 "$EDGE" /tenants --header "Content-Type: application/json" --post-data "$NEW"
expect 403 "$DIRECTORY" /tenants --header "Content-Type: application/json" --post-data "$NEW"
expect 401 synthetic-sandbox-tenancy-organizer-token /tenants --header "Content-Type: application/json" \
  --post-data "$NEW"
pass "no workload takes a route of a person and the temporary caller is gone"

epoch=$(psql_admin "$DB" -c "SELECT epoch FROM security_epoch")
psql_admin "$DB" -c "SET ROLE tenancy_policy_owner" \
  -c "INSERT INTO tenant VALUES ('$TENANT', 'Smoke', 'ACTIVE', 1, $epoch)" \
  -c "INSERT INTO book (id, tenant_id, name, state, version, confirmed_epoch) \
    VALUES ('$BOOK', '$TENANT', 'Smoke', 'DRAFT', 1, $epoch)" \
  -c "INSERT INTO book_fence (book_id, tenant_id, epoch, version, state) \
    VALUES ('$BOOK', '$TENANT', $epoch, 1, 'BLOCKED')" >/dev/null
expect 200 "$DIRECTORY" "/directory?after=0"

for host in postgres control-postgres; do
  if compose exec -T tenancy-policy getent hosts "$host" >/dev/null 2>&1; then
    fail "tenancy-policy resolves $host"
  fi
done
allowed=$(psql_admin postgres -c "SELECT has_database_privilege('tenancy_policy_app', 'db_sports_catalog', 'CONNECT')")
[ "$allowed" = f ] || fail "tenancy_policy_app can reach db_sports_catalog"
pass "tenancy-policy reaches no financial or control cluster and no other database"

fingerprint() {
  for table in $(psql_admin "$DB" -c "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY 1"); do
    psql_admin "$DB" -c "SELECT '$table', count(*), coalesce(md5(string_agg(t::text, ',' ORDER BY t::text)), '') FROM $table t"
  done
}
compose stop --timeout 30 tenancy-policy >/dev/null 2>&1
# A-REC-03. The owner of the database stands in for an activation: the backup then holds an active book with an open
# fence.
psql_admin "$DB" -c "SET ROLE tenancy_policy_owner" -c "UPDATE book SET state = 'ACTIVE' WHERE id = '$BOOK'" \
  -c "UPDATE book_fence SET state = 'OPEN', version = version + 1 WHERE book_id = '$BOOK'" >/dev/null
fence() { psql_admin "$DB" -c "SELECT state FROM book_fence WHERE book_id = '$BOOK'"; }
before=$(fingerprint)
# Row-level security is on: the backup role dumps with it enabled and its policy shows it every row.
compose exec -T catalog-postgres pg_dump -U tenancy_policy_backup --enable-row-security --format=custom \
  --file="/tmp/$DB.dump" "$DB"
psql_admin postgres -c "DROP DATABASE $DB WITH (FORCE)" >/dev/null
psql_admin postgres -c "CREATE DATABASE $DB OWNER tenancy_policy_owner" >/dev/null
psql_admin postgres -c "REVOKE CONNECT, TEMPORARY ON DATABASE $DB FROM PUBLIC" \
  -c "GRANT CONNECT ON DATABASE $DB TO tenancy_policy_app, tenancy_policy_backup, tenancy_policy_ro" >/dev/null
compose exec -T catalog-postgres pg_restore -U catalog_admin --exit-on-error --dbname="$DB" "/tmp/$DB.dump"
compose exec -T catalog-postgres rm -f "/tmp/$DB.dump"
[ "$before" = "$(fingerprint)" ] || fail "$DB differs after restore"
[ "$(fence)" = OPEN ] || fail "the drill expects the restored fence to be open"

# The restore procedure: the floor is raised first, so that the restored epoch keeps the service closed.
stored=$(psql_admin "$DB" -c "SELECT epoch FROM security_epoch")
EBENYRA_SECURITY_EPOCH_FLOOR=$((stored + 1))
export EBENYRA_SECURITY_EPOCH_FLOOR
compose up --detach --no-deps --wait --wait-timeout 120 tenancy-policy >/dev/null 2>&1 || fail "no restart"
expect 503 "$DIRECTORY" "/directory?after=0"
psql_admin "$DB" -c "SET ROLE tenancy_policy_owner" -c "UPDATE security_epoch SET epoch = $EBENYRA_SECURITY_EPOCH_FLOOR" \
  >/dev/null
expect 200 "$DIRECTORY" "/directory?after=0"
[ "$(psql_admin "$DB" -c "SELECT epoch FROM directory_head")" = "$EBENYRA_SECURITY_EPOCH_FLOOR" ] \
  || fail "the new epoch did not reseed the directory"
[ "$(fence)" = BLOCKED ] || fail "a book that nobody confirmed since the restore is open"
pass "a fence that the backup held open is blocked in the new epoch"
pass "restored, closed below the raised floor, then open with a new write under the runtime role"
