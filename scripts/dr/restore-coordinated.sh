#!/bin/sh
# Restores some or all of the databases of a coordinated backup into the sandbox, one at a time, with the services
# stopped, and starts the services again. It restores data and database privileges and nothing else.
#
# It is the data step of a recovery, not a recovery. It refuses unless
#   - the manifest of the directory is the one that the control plane registered at the given checkpoint sequence,
#   - the control plane is FENCED or RESTORING and its incident declared that very checkpoint (sequence and digest),
#   - every dump matches the manifest, and every restored copy shows the facts (migration, gate, watermark and the
#     fingerprint of data, functions, triggers, privileges and sequences) that the manifest states.
# Each database is restored into a temporary database first and takes the place of the old one only when it has been
# checked. After the services are started again, every gate must be fenced.
#
# EBENYRA_DR_ALLOW_OPEN=yes is a drill of an open sandbox and is accepted only when the script and the control plane
# both say sandbox and local-sandbox. It skips the declaration check and nothing else.
#
# usage: sh scripts/dr/restore-coordinated.sh <compose project> <backup directory> <checkpoint sequence> <databases...>
set -eu
cd "$(git rev-parse --show-toplevel)"
DR_PROJECT=${1:?compose project name}
dir=${2:?backup directory}
sequence=${3:?the checkpoint sequence that the incident declared}
shift 3
. scripts/dr/lib.sh
[ "$#" -gt 0 ] || dr_fail "name the databases to restore: any of $DR_ORDER"
case "$sequence" in '' | *[!0-9]*) dr_fail "the checkpoint sequence is a number" ;; esac

manifest="$dir/manifest.json"
[ -f "$manifest" ] || dr_fail "$dir has no manifest"
digest=$(dr_sha256 < "$manifest")
[ "$digest" = "$(cat "$dir/manifest.digest")" ] || dr_fail "the manifest was changed"

# The manifest is the registered set of that sequence, as the control plane holds it.
registered=$(dr_control GET "/checkpoints/registrations/by-sequence/$sequence" recovery-operator)
echo "$registered" | grep -q ' 200' || dr_fail "the control plane has no registered checkpoint $sequence: $registered"
[ "$(echo "$registered" | sed -n 's/.*"manifestDigest":"\([0-9a-f]*\)".*/\1/p')" = "$digest" ] \
  || dr_fail "the manifest in $dir is not the set that the control plane registered as checkpoint $sequence"

for db in "$@"; do
  case " $DR_ORDER " in *" $db "*) ;; *) dr_fail "$db is not one of $DR_ORDER" ;; esac
  expected=$(dr_manifest_field "$manifest" "$db" sha256)
  [ -n "$expected" ] || dr_fail "$db is not in the manifest"
  [ "$(dr_sha256 < "$dir/$db.dump")" = "$expected" ] || dr_fail "$dir/$db.dump does not match the manifest"
done

state=$(dr_control GET /state recovery-operator)
phase=$(echo "$state" | sed -n 's/.*"phase":"\([A-Z_]*\)".*/\1/p')
incident=$(echo "$state" | sed -n 's/.*"incidentId":"\([0-9a-f-]*\)".*/\1/p')
case "$phase" in
  FENCED | RESTORING)
    [ -n "$incident" ] || dr_fail "the control plane is $phase and names no incident"
    declared=$(dr_control GET "/incidents/$incident" recovery-operator)
    [ "$(echo "$declared" | sed -n 's/.*"checkpointSequence":\([0-9]*\).*/\1/p')" = "$sequence" ] \
      || dr_fail "the incident did not declare checkpoint $sequence: declare the restore first"
    [ "$(echo "$declared" | sed -n 's/.*"checkpointDigest":"\([0-9a-f]*\)".*/\1/p')" = "$digest" ] \
      || dr_fail "the incident declared another set than the manifest in $dir"
    ;;
  *)
    [ "${EBENYRA_DR_ALLOW_OPEN:-}" = yes ] || dr_fail "the control plane is $phase: open an incident and declare the restore first"
    environment=$(echo "$state" | sed -n 's/.*"environment":"\([A-Za-z0-9._-]*\)".*/\1/p')
    deployment=$(echo "$state" | sed -n 's/.*"deployment":"\([A-Za-z0-9._-]*\)".*/\1/p')
    if [ "$DR_ENVIRONMENT" != sandbox ] || [ "$DR_DEPLOYMENT" != local-sandbox ] \
      || [ "$environment" != sandbox ] || [ "$deployment" != local-sandbox ]; then
      dr_fail "EBENYRA_DR_ALLOW_OPEN is a drill of the sandbox only (script: $DR_ENVIRONMENT/$DR_DEPLOYMENT, control plane: $environment/$deployment)"
    fi
    echo "WARNING: restoring into a sandbox that is $phase; this is a drill, not a recovery" >&2
    ;;
esac

cleanup() {
  for db in $DR_ORDER; do
    dr_drop_database "$db" "restore_$db" 2>/dev/null || :
  done
  dr_compose exec -T postgres sh -c 'rm -f /tmp/dr_restore_*.dump' >/dev/null 2>&1 || :
}
trap cleanup EXIT

dr_compose stop --timeout 30 wallet ledger transactions reconciliation >/dev/null 2>&1
for db in "$@"; do
  # Into a temporary database, and checked against the manifest, before anything is replaced.
  dr_scratch_report restore "$db" "$dir/$db.dump"
  for pair in "flyway:$R_FLYWAY" "gateEpoch:$R_GATE_EPOCH" "gatePhase:$R_GATE_PHASE" "watermark:$R_WATERMARK" "tableFingerprint:$R_TABLES"; do
    field=${pair%%:*}
    value=${pair#*:}
    [ "$(dr_manifest_field "$manifest" "$db" "$field")" = "$value" ] \
      || dr_fail "the restored copy of $db shows $field=$value and the manifest states another; db_$db was not replaced"
  done
  # Break-glass, superuser: replacing a live database needs a role that may end the sessions of the runtime roles and
  # rename databases. The restore role may not, and nothing here narrows what this credential can do. Everything
  # before this line, including the restore of the dump and every fact read from the copy, needed no superuser.
  dr_psql postgres -c "DROP DATABASE db_$db WITH (FORCE)" >/dev/null
  dr_psql postgres -c "ALTER DATABASE restore_$db RENAME TO db_$db" >/dev/null
  # Database privileges live outside a single-database dump and are applied again by the procedure.
  dr_connect_grants "$db" "db_$db"
  dr_pass "restored db_$db from $dir, checked against the manifest first"
done
dr_compose up --detach --wait --wait-timeout 180 wallet ledger transactions reconciliation >/dev/null 2>&1 \
  || dr_fail "the services did not become ready on the restored databases"
dr_pass "the services are ready on the restored databases"

# A restored gate may say OPEN at an older epoch. Every service must have fenced it again from its lease.
if [ "${EBENYRA_DR_ALLOW_OPEN:-}" != yes ]; then
  tries=0
  while :; do
    open=""
    for db in $DR_ORDER; do
      [ "$(dr_psql_as "${db}_ro" "db_$db" -c "SELECT phase FROM recovery_gate")" = OPEN ] && open="$open $db"
    done
    [ -z "$open" ] && break
    tries=$((tries + 1))
    [ "$tries" -lt 30 ] || dr_fail "the gate of$open is still OPEN after the restore"
    sleep 2
  done
  dr_pass "no gate is open after the restore"
fi
