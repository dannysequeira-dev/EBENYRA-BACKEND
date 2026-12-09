#!/bin/sh
# A coordinated logical backup of the four financial databases of the sandbox, in the fixed order
# (Ledger, Wallet, Transactions, Reconciliation), with verification in scratch databases and the
# canonical ebenyra-backup/3 manifest that the recovery control plane registers. The third format adds the scopes
# (tenant.book) that the restored copies of the Wallet, Ledger and Transactions dumps hold (scripts/dr/scopes.sql, ADR-022).
# It states which scopes the SET held: not scopes that were created after it, and not scopes that a surviving service
# holds and the set does not.
#
# usage: sh scripts/dr/backup-coordinated.sh <compose project> <output directory> [created by]
#
# It never changes the recovery epoch and never touches the control plane. It holds no superuser credential: each
# dump is made by the backup role of its service, each scratch copy by the restore role, each read by the backup role. What it proves is limited:
# the dumps restore, and the facts in the manifest are those of the restored copies. The services keep
# running, so the dumps are not of one instant. That is why the order matters and why the manifest
# states which owner operations the later Transactions dump does not cover. This is not a point in
# time recovery, an RPO or an RTO claim. The independent check of the set is verify-backup.sh, run later
# with another credential. On any failure the dumps of this run are removed: they are not encrypted.
set -eu
cd "$(git rev-parse --show-toplevel)"
DR_PROJECT=${1:?compose project name}
out=${2:?output directory}
created_by=${3:-sandbox-backup-job}
. scripts/dr/lib.sh
dr_require_name "created by" "$created_by"

mkdir -p "$out"
work=$(mktemp -d)
finished=no
cleanup() {
  dr_drop_scratch verify
  dr_compose exec -T postgres sh -c 'rm -f /tmp/dr_*.dump' >/dev/null 2>&1 || :
  rm -rf "$work"
  if [ "$finished" != yes ]; then
    rm -f "$out"/*.dump "$out"/manifest.json "$out"/manifest.digest "$out"/verification-report.txt
  fi
}
trap cleanup EXIT

report="$work/report.txt"
: > "$report"
databases_json=""
separator=""
epochs=""

for db in $DR_ORDER; do
  # The dump is made by the backup role of the service, which can read the database and write nothing.
  lsn_before=$(dr_psql_as "${db}_backup" "db_$db" -c "SELECT pg_current_wal_lsn()")
  dr_compose exec -T postgres pg_dump -U "${db}_backup" --format=custom --file="/tmp/dr_$db.dump" "db_$db"
  lsn_after=$(dr_psql_as "${db}_backup" "db_$db" -c "SELECT pg_current_wal_lsn()")
  dr_compose cp "postgres:/tmp/dr_$db.dump" "$out/$db.dump" >/dev/null
  dr_compose exec -T postgres rm -f "/tmp/dr_$db.dump"

  # Verification: the dump is restored into a scratch database, and every fact is read from the copy.
  dr_scratch_report verify "$db" "$out/$db.dump"
  echo "$R_LINE" >> "$report"
  case "$R_GATE_PHASE" in OPEN) ;; *) dr_fail "$db was dumped while its gate was $R_GATE_EPOCH $R_GATE_PHASE; only an open deployment is backed up" ;; esac
  epochs="$epochs $R_GATE_EPOCH"

  databases_json="$databases_json$separator{\"name\":\"$db\",\"file\":\"$db.dump\",\"sha256\":\"$R_FILE\",\"flyway\":\"$R_FLYWAY\",\"gateEpoch\":$R_GATE_EPOCH,\"gatePhase\":\"$R_GATE_PHASE\",\"watermark\":$R_WATERMARK,\"walLsnBefore\":\"$lsn_before\",\"walLsnAfter\":\"$lsn_after\",\"tableFingerprint\":\"$R_TABLES\"}"
  separator=","
done

# All four gates are of one epoch. A set whose gates disagree was taken across an incident.
[ "$(printf '%s\n' $epochs | sort -u | wc -l | tr -d ' ')" = 1 ] || dr_fail "the gates of the four databases are of different epochs:$epochs"

dr_consistency verify "$work" "$report"
dr_scopes verify "$work"
echo "$S_REPORT" >> "$report"
covered=true
[ "$C_UNCOVERED" = 0 ] || covered=false
cp "$report" "$out/verification-report.txt"
report_digest=$(dr_sha256 < "$report")

# The one encoding that the control plane accepts: fixed key order, no spaces, no final line feed.
printf '{"format":"ebenyra-backup/3","environment":"%s","deployment":"%s","createdBy":"%s","dumpOrder":["ledger","wallet","transactions","reconciliation"],"databases":[%s],"consistency":{"criterion":"owners-before-transactions","ownerOperationsCovered":%s,"rollForwardObligations":%s,"obligationsDigest":"%s"},"expectedScopes":%s,"verificationReportDigest":"%s"}' \
  "$DR_ENVIRONMENT" "$DR_DEPLOYMENT" "$created_by" "$databases_json" "$covered" "$C_OBLIGATIONS" "$C_OBLIGATIONS_DIGEST" "$S_JSON" "$report_digest" > "$out/manifest.json"
dr_sha256 < "$out/manifest.json" > "$out/manifest.digest"
[ "$covered" = true ] || dr_fail "$C_UNCOVERED owner operations are not in the Transactions dump; the set is not consistent"
finished=yes
dr_pass "coordinated backup written to $out (manifest $(cat "$out/manifest.digest")); it is not verified until verify-backup.sh has run"
