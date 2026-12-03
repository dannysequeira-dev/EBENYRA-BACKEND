#!/bin/sh
# A coordinated logical backup of the four financial databases of the sandbox, in the fixed order
# (Ledger, Wallet, Transactions, Reconciliation), with verification in scratch databases and the
# canonical ebenyra-backup/2 manifest that the recovery control plane registers.
#
# usage: sh scripts/dr/backup-coordinated.sh <compose project> <output directory> [created by]
#
# It never changes the recovery epoch and never touches the control plane. What it proves is limited:
# the dumps restore, and the facts in the manifest are those of the restored copies. The services keep
# running, so the dumps are not of one instant. That is why the order matters and why the manifest
# states which owner operations the later Transactions dump does not cover. This is not a point in
# time recovery, an RPO or an RTO claim.
set -eu
cd "$(git rev-parse --show-toplevel)"
DR_PROJECT=${1:?compose project name}
out=${2:?output directory}
created_by=${3:-sandbox-backup-job}
. scripts/dr/lib.sh

mkdir -p "$out"
work=$(mktemp -d)
trap 'for db in $DR_ORDER; do dr_psql postgres -c "DROP DATABASE IF EXISTS verify_$db WITH (FORCE)" >/dev/null 2>&1 || :; done; rm -rf "$work"' EXIT

report="$work/report.txt"
: > "$report"
databases_json=""
separator=""

for db in $DR_ORDER; do
  lsn_before=$(dr_psql postgres -c "SELECT pg_current_wal_lsn()")
  dr_compose exec -T postgres pg_dump -U sandbox_admin --format=custom --file="/tmp/dr_$db.dump" "db_$db"
  lsn_after=$(dr_psql postgres -c "SELECT pg_current_wal_lsn()")
  dr_compose cp "postgres:/tmp/dr_$db.dump" "$out/$db.dump" >/dev/null
  dr_compose exec -T postgres rm -f "/tmp/dr_$db.dump"
  file_digest=$(dr_sha256 < "$out/$db.dump")

  # Verification: the dump is restored into a scratch database, and every fact is read from the copy.
  dr_psql postgres -c "DROP DATABASE IF EXISTS verify_$db WITH (FORCE)" >/dev/null
  dr_psql postgres -c "CREATE DATABASE verify_$db OWNER ${db}_owner" >/dev/null
  dr_compose cp "$out/$db.dump" "postgres:/tmp/dr_verify_$db.dump" >/dev/null
  dr_compose exec -T postgres pg_restore -U sandbox_admin --exit-on-error --dbname="verify_$db" "/tmp/dr_verify_$db.dump"
  dr_compose exec -T postgres rm -f "/tmp/dr_verify_$db.dump"
  flyway=$(dr_psql "verify_$db" -c "SELECT max(version::int) FROM flyway_schema_history WHERE success")
  gate=$(dr_psql "verify_$db" -c "SELECT epoch || ' ' || phase FROM recovery_gate")
  gate_epoch=${gate% *}
  gate_phase=${gate#* }
  watermark=$(dr_psql "verify_$db" -c "SELECT last_value FROM recovery_watermark")
  fingerprint=$(dr_fingerprint "verify_$db" | dr_sha256)
  echo "$db flyway=$flyway gate=$gate watermark=$watermark file=$file_digest tables=$fingerprint" >> "$report"

  case "$gate_phase" in OPEN) ;; *) dr_fail "$db was dumped while its gate was $gate_phase; only an open deployment is backed up" ;; esac

  databases_json="$databases_json$separator{\"name\":\"$db\",\"file\":\"$db.dump\",\"sha256\":\"$file_digest\",\"flyway\":\"$flyway\",\"gateEpoch\":$gate_epoch,\"gatePhase\":\"$gate_phase\",\"watermark\":$watermark,\"walLsnBefore\":\"$lsn_before\",\"walLsnAfter\":\"$lsn_after\",\"tableFingerprint\":\"$fingerprint\"}"
  separator=","
done

# Consistency, offline: no cross-database SQL. Operation identifiers are exported from the verified
# copies and compared as files.
dr_psql verify_ledger -c "SELECT DISTINCT operation_id FROM journal" | sort -u > "$work/ledger.ids"
dr_psql verify_wallet -c "SELECT DISTINCT operation_id FROM operation_claim" | sort -u > "$work/wallet.ids"
dr_psql verify_transactions -c "SELECT id FROM money_operation" | sort -u > "$work/transactions.ids"
dr_psql verify_transactions -c "SELECT DISTINCT o.id FROM money_operation o JOIN step_receipt r ON r.operation_id = o.id
  WHERE r.step IN ('LEDGER_POST', 'LEDGER_REVERSE')" | sort -u > "$work/transactions.ledger.ids"
sort -u "$work/ledger.ids" "$work/wallet.ids" > "$work/owners.ids"
uncovered=$(comm -23 "$work/owners.ids" "$work/transactions.ids" | wc -l | tr -d ' ')
comm -23 "$work/transactions.ledger.ids" "$work/ledger.ids" > "$work/obligations.ids"
obligations=$(wc -l < "$work/obligations.ids" | tr -d ' ')
obligations_digest=$(dr_sha256 < "$work/obligations.ids")
covered=true
[ "$uncovered" = 0 ] || covered=false
echo "owner operations not in the Transactions dump: $uncovered" >> "$report"
echo "recorded ledger steps without a journal in the Ledger dump: $obligations" >> "$report"
cp "$report" "$out/verification-report.txt"
report_digest=$(dr_sha256 < "$report")

# The one encoding that the control plane accepts: fixed key order, no spaces, no final line feed.
printf '{"format":"ebenyra-backup/2","environment":"%s","deployment":"%s","createdBy":"%s","dumpOrder":["ledger","wallet","transactions","reconciliation"],"databases":[%s],"consistency":{"criterion":"owners-before-transactions","ownerOperationsCovered":%s,"rollForwardObligations":%s,"obligationsDigest":"%s"},"verificationReportDigest":"%s"}' \
  "$DR_ENVIRONMENT" "$DR_DEPLOYMENT" "$created_by" "$databases_json" "$covered" "$obligations" "$obligations_digest" "$report_digest" > "$out/manifest.json"
dr_sha256 < "$out/manifest.json" > "$out/manifest.digest"
echo "$report_digest" > "$out/verification-report.digest"
[ "$covered" = true ] || dr_fail "$uncovered owner operations are not in the Transactions dump; the set is not consistent"
dr_pass "coordinated backup written to $out (manifest $(cat "$out/manifest.digest"))"
