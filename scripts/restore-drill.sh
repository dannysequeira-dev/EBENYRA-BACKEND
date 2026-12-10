#!/bin/sh
# Logical backup and restore of every service database in a running sandbox, one database at a time:
# dump, DROP the database, recreate it, restore, and prove the data and the isolation came back.
# Called by check-images.sh. Usage: sh scripts/restore-drill.sh <compose project>
#
# This proves the logical procedure on synthetic data. It is not a production backup, point-in-time
# recovery, cross-database consistency or RPO/RTO claim (gate G6).
set -eu
cd "$(git rev-parse --show-toplevel)"
project=${1:?compose project name}
# Git Bash on Windows would otherwise rewrite container paths such as /tmp.
export MSYS_NO_PATHCONV=1
# The keys of this run, if the image gate generated them, so that a service started again has the
# same configuration as before.
compose() {
  if [ -f .artifacts/recovery/public/recovery.env ]; then
    docker compose -p "$project" --env-file .artifacts/recovery/public/recovery.env -f deploy/compose.sandbox.yaml "$@"
  else
    docker compose -p "$project" -f deploy/compose.sandbox.yaml "$@"
  fi
}
fail() { echo "RESTORE FAILURE: $*" >&2; exit 1; }

DATABASES="wallet ledger transactions reconciliation"

psql_admin() {
  database=$1
  shift
  compose exec -T postgres psql -v ON_ERROR_STOP=1 -At -U sandbox_admin -d "$database" "$@" | tr -d '\r'
}

# Row count and an order-independent content digest of every table, flyway history included.
fingerprint() {
  for table in $(psql_admin "$1" -c "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY 1"); do
    psql_admin "$1" -c "SELECT '$table', count(*),
      coalesce(md5(string_agg(md5(t::text), '' ORDER BY md5(t::text))), '-') FROM \"$table\" t"
  done
}

# Services stop first so the backup is quiescent and the drop cannot race a writer.
compose stop --timeout 30 $DATABASES >/dev/null 2>&1

for svc in $DATABASES; do
  db="db_$svc"
  before=$(fingerprint "$db")
  [ -n "$before" ] || fail "$db has no tables"
  # The dump is made by the backup role, which can read and cannot write. The replacement of the live database below
  # is the superuser break-glass step: nothing narrower may end sessions and drop a database.
  compose exec -T postgres pg_dump -U "${svc}_backup" --format=custom --file="/tmp/$db.dump" "$db"
  psql_admin postgres -c "DROP DATABASE $db WITH (FORCE)" >/dev/null
  psql_admin postgres -c "CREATE DATABASE $db OWNER ${svc}_owner" >/dev/null
  # Database privileges live outside a single-database dump and must be re-applied by the procedure.
  psql_admin postgres -c "REVOKE CONNECT, TEMPORARY ON DATABASE $db FROM PUBLIC" \
    -c "GRANT CONNECT ON DATABASE $db TO ${svc}_app, ${svc}_gate, ${svc}_backup, ${svc}_ro" >/dev/null
  compose exec -T postgres pg_restore -U sandbox_admin --exit-on-error --dbname="$db" "/tmp/$db.dump"
  compose exec -T postgres rm -f "/tmp/$db.dump"
  after=$(fingerprint "$db")
  [ "$before" = "$after" ] || fail "$db differs after restore"
  echo "restored $db: $(echo "$after" | wc -l | tr -d ' ') tables identical"
done

for svc in $DATABASES; do
  for other in $DATABASES; do
    [ "$svc" = "$other" ] && continue
    allowed=$(psql_admin postgres -c "SELECT has_database_privilege('${svc}_app', 'db_$other', 'CONNECT')")
    [ "$allowed" = "f" ] || fail "${svc}_app can reach db_$other after restore"
  done
done
tamper=$(psql_admin db_ledger -c "SELECT has_table_privilege('ledger_app', 'journal', 'UPDATE')")
[ "$tamper" = "f" ] || fail "ledger_app gained UPDATE on journal"
for svc in $DATABASES; do
  gate=$(psql_admin "db_$svc" -c "SELECT has_column_privilege('${svc}_app', 'recovery_gate', 'epoch', 'UPDATE')
    OR has_table_privilege('${svc}_app', 'recovery_gate_event', 'INSERT')
    OR has_table_privilege('${svc}_backup', 'recovery_gate', 'UPDATE') OR has_table_privilege('${svc}_ro', 'recovery_gate', 'UPDATE')")
  [ "$gate" = "f" ] || fail "a role other than ${svc}_gate can write the recovery gate of db_$svc after restore"
  [ "$(psql_admin "db_$svc" -c "SELECT has_column_privilege('${svc}_gate', 'recovery_gate', 'epoch', 'UPDATE')")" = t ]     || fail "${svc}_gate lost the right to move the gate of db_$svc after restore"
done
triggers=$(psql_admin db_ledger -c "SELECT count(*) FROM pg_trigger WHERE tgname IN
  ('journal_valid', 'journal_line_valid', 'journal_append_only', 'journal_line_append_only')
  AND tgenabled = 'O'")
[ "$triggers" = "4" ] || fail "ledger guard triggers are missing after restore"

compose up --detach --wait --wait-timeout 180 $DATABASES >/dev/null 2>&1 \
  || fail "services did not become ready on the restored databases"
