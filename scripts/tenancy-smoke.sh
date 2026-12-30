#!/bin/sh
# Smoke and restore drill of tenancy-policy (S01) in a running sandbox. Called by check-images.sh.
# It prepares an organization with the temporary organizer, shows that nothing can activate a book, that the service
# reaches no financial cluster, and that a logical dump, drop and restore is followed by a closed service until the
# epoch is raised, and then by a new write under the runtime role, with the fence of a book that was suspended after
# the backup still blocked. Usage: sh scripts/tenancy-smoke.sh <compose project>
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
OPERATOR=00000000-0000-4000-8000-000000000003
TOKEN=synthetic-sandbox-tenancy-organizer-token
API=http://127.0.0.1:8080/internal/v1/tenancy
DB=db_tenancy_policy

call() {
  compose exec -T tenancy-policy sh -c 'wget -S -q -O - "$@" 2>&1 || :' call "$@" | tr -d '\r'
}
# $1 path, $2 idempotency key, $3 the other members of the body
send() {
  call --header "Authorization: Bearer $TOKEN" --header "Content-Type: application/json" \
    --post-data "{\"idempotencyKey\":\"$2\",\"reason\":\"smoke\",$3}" "$API$1"
}
expect() {
  status=$1
  shift
  answer=$(send "$@")
  echo "$answer" | grep -q " $status" || fail "$1 answered other than $status: $answer"
}
psql_admin() {
  database=$1
  shift
  compose exec -T catalog-postgres psql -U catalog_admin -d "$database" -v ON_ERROR_STOP=1 -At "$@" | tr -d '\r'
}

call "$API/changes/$TENANT" | grep -q ' 401' || fail "an unauthenticated call was not refused"

expect 200 /tenants smoke-tenant "\"tenantId\":\"$TENANT\",\"name\":\"Smoke\""
expect 200 /operators smoke-operator "\"tenantId\":\"$TENANT\",\"operatorId\":\"$OPERATOR\",\"name\":\"Smoke\""
expect 200 /books smoke-book "\"tenantId\":\"$TENANT\",\"bookId\":\"$BOOK\",\"name\":\"Smoke\""
expect 200 "/tenants/$TENANT/state" smoke-active "\"state\":\"ACTIVE\",\"expectedVersion\":1"
expect 202 "/books/$BOOK/operator" smoke-assign "\"tenantId\":\"$TENANT\",\"operatorId\":\"$OPERATOR\",\"expectedVersion\":1"
change=$(psql_admin "$DB" -c "SELECT id || ' ' || digest FROM change_request WHERE action = 'BOOK_OPERATOR' LIMIT 1")
expect 403 "/changes/${change% *}/decision" smoke-self "\"digest\":\"${change#* }\",\"decision\":\"APPROVE\""
expect 409 "/books/$BOOK/activation" smoke-activation "\"tenantId\":\"$TENANT\",\"expectedVersion\":1"
[ "$(psql_admin "$DB" -c "SELECT state FROM book WHERE id = '$BOOK'")" = DRAFT ] || fail "the book left DRAFT"
[ "$(psql_admin "$DB" -c "SELECT state FROM book_fence WHERE book_id = '$BOOK'")" = BLOCKED ] || fail "the fence is open"
pass "an organization is prepared, nobody approves alone and no book is activated"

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
# A-REC-03. Deployed code cannot activate a book, so the owner of the database stands in for an activation: the
# backup then holds an active book with an open fence.
psql_admin "$DB" -c "SET ROLE tenancy_policy_owner" -c "UPDATE book SET state = 'ACTIVE' WHERE id = '$BOOK'" \
  -c "UPDATE book_fence SET state = 'OPEN', version = version + 1 WHERE book_id = '$BOOK'" >/dev/null
fence() { psql_admin "$DB" -c "SELECT state FROM book_fence WHERE book_id = '$BOOK'"; }
before=$(fingerprint)
# Row-level security is on: the backup role dumps with it enabled and its policy shows it every row.
compose exec -T catalog-postgres pg_dump -U tenancy_policy_backup --enable-row-security --format=custom \
  --file="/tmp/$DB.dump" "$DB"
# After the backup the tenant is suspended: the restore will lose that suspension.
compose up --detach --no-deps --wait --wait-timeout 120 tenancy-policy >/dev/null 2>&1 || fail "no restart"
expect 200 "/tenants/$TENANT/state" smoke-suspend "\"state\":\"SUSPENDED\",\"expectedVersion\":2"
[ "$(fence)" = BLOCKED ] || fail "the suspension did not block the fence"
compose stop --timeout 30 tenancy-policy >/dev/null 2>&1
psql_admin postgres -c "DROP DATABASE $DB WITH (FORCE)" >/dev/null
psql_admin postgres -c "CREATE DATABASE $DB OWNER tenancy_policy_owner" >/dev/null
psql_admin postgres -c "REVOKE CONNECT, TEMPORARY ON DATABASE $DB FROM PUBLIC" \
  -c "GRANT CONNECT ON DATABASE $DB TO tenancy_policy_app, tenancy_policy_backup, tenancy_policy_ro" >/dev/null
compose exec -T catalog-postgres pg_restore -U catalog_admin --exit-on-error --dbname="$DB" "/tmp/$DB.dump"
compose exec -T catalog-postgres rm -f "/tmp/$DB.dump"
[ "$before" = "$(fingerprint)" ] || fail "$DB differs after restore"
[ "$(fence)" = OPEN ] || fail "the drill expects the restored fence to have lost the suspension"

# The restore procedure: the floor is raised first, so that the restored epoch keeps the service closed.
stored=$(psql_admin "$DB" -c "SELECT epoch FROM security_epoch")
EBENYRA_SECURITY_EPOCH_FLOOR=$((stored + 1))
export EBENYRA_SECURITY_EPOCH_FLOOR
compose up --detach --no-deps --wait --wait-timeout 120 tenancy-policy >/dev/null 2>&1 || fail "no restart"
FRESH="\"tenantId\":\"$TENANT\",\"capitalPoolId\":\"00000000-0000-4000-8000-000000000004\",\"name\":\"After\""
expect 503 /capital-pools smoke-closed "$FRESH"
psql_admin "$DB" -c "SET ROLE tenancy_policy_owner" -c "UPDATE security_epoch SET epoch = $EBENYRA_SECURITY_EPOCH_FLOOR" \
  >/dev/null
expect 200 /capital-pools smoke-after "$FRESH"
[ "$(psql_admin "$DB" -c "SELECT epoch FROM directory_head")" = "$EBENYRA_SECURITY_EPOCH_FLOOR" ] \
  || fail "the new epoch did not reseed the directory"
[ "$(fence)" = BLOCKED ] || fail "a book suspended after the backup is open again after the restore"
pass "a suspension lost by the restore does not reopen the book"
pass "restored, closed below the raised floor, then open with a new write under the runtime role"
