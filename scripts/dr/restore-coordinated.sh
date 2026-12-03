#!/bin/sh
# Restores some or all of the databases of a coordinated backup into the sandbox, one at a time,
# with the services stopped, and starts the services again. It restores data and database
# privileges and nothing else.
#
# It is the data step of a recovery, not a recovery. A restore that nobody declares to the control
# plane is a restore the services cannot tell from the present, unless it is to an older epoch. Open an
# incident, declare the checkpoint, then restore, then reassert and reconcile as the runbook says
# (docs/operations/disaster-recovery.md). The script refuses to run unless the control plane is in the
# fenced or restoring phase, or the caller says that this is a drill of an open sandbox.
#
# usage: sh scripts/dr/restore-coordinated.sh <compose project> <backup directory> <databases...>
#        EBENYRA_DR_ALLOW_OPEN=yes ...   (a drill of an open sandbox, which is not a recovery)
set -eu
cd "$(git rev-parse --show-toplevel)"
DR_PROJECT=${1:?compose project name}
dir=${2:?backup directory}
shift 2
. scripts/dr/lib.sh
[ "$#" -gt 0 ] || dr_fail "name the databases to restore: any of $DR_ORDER"

[ -f "$dir/manifest.json" ] || dr_fail "$dir has no manifest"
[ "$(dr_sha256 < "$dir/manifest.json")" = "$(cat "$dir/manifest.digest")" ] || dr_fail "the manifest was changed"
for db in "$@"; do
  case " $DR_ORDER " in *" $db "*) ;; *) dr_fail "$db is not one of $DR_ORDER" ;; esac
  expected=$(sed -n "s/.*{\"name\":\"$db\",\"file\":\"[^\"]*\",\"sha256\":\"\([0-9a-f]*\)\".*/\1/p" "$dir/manifest.json")
  [ -n "$expected" ] || dr_fail "$db is not in the manifest"
  [ "$(dr_sha256 < "$dir/$db.dump")" = "$expected" ] || dr_fail "$dir/$db.dump does not match the manifest"
done

phase=$(dr_control GET /state recovery-operator | sed -n 's/.*"phase":"\([A-Z_]*\)".*/\1/p')
case "$phase" in
  FENCED | RESTORING) ;;
  *)
    [ "${EBENYRA_DR_ALLOW_OPEN:-}" = yes ] || dr_fail "the control plane is $phase: open an incident and declare the restore first"
    echo "WARNING: restoring into a sandbox that is $phase; this is a drill, not a recovery" >&2
    ;;
esac

dr_compose stop --timeout 30 wallet ledger transactions reconciliation >/dev/null 2>&1
for db in "$@"; do
  dr_psql postgres -c "DROP DATABASE db_$db WITH (FORCE)" >/dev/null
  dr_psql postgres -c "CREATE DATABASE db_$db OWNER ${db}_owner" >/dev/null
  # Database privileges live outside a single-database dump and are applied again by the procedure.
  dr_psql postgres -c "REVOKE CONNECT, TEMPORARY ON DATABASE db_$db FROM PUBLIC" \
    -c "GRANT CONNECT ON DATABASE db_$db TO ${db}_app" >/dev/null
  dr_compose cp "$dir/$db.dump" "postgres:/tmp/dr_restore_$db.dump" >/dev/null
  dr_compose exec -T postgres pg_restore -U sandbox_admin --exit-on-error --dbname="db_$db" "/tmp/dr_restore_$db.dump"
  dr_compose exec -T postgres rm -f "/tmp/dr_restore_$db.dump"
  dr_pass "restored db_$db from $dir"
done
dr_compose up --detach --wait --wait-timeout 180 wallet ledger transactions reconciliation >/dev/null 2>&1 \
  || dr_fail "the services did not become ready on the restored databases"
dr_pass "the services are ready on the restored databases"
