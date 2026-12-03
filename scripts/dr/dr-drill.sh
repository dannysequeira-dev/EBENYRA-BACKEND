#!/bin/sh
# The disaster-recovery drill of the local sandbox. It runs the real scripts against a running, open
# sandbox: a coordinated backup, a tampered manifest and a registrar that tries to verify (both must be
# refused), registration and verification of the set with the real control plane, an idempotent second
# registration, a refused restore while the deployment is open, and a restore of the Transactions database
# that proves the data and the schema come back identical.
#
# It does not run a recovery: no incident, no approvals and no reopening (those need the signing keys of
# the two authorities, which this script never holds). Run it with `sh scripts/dr/dr-drill.sh <project>`
# against a sandbox that the image gate has opened; check-images.sh does.
#
# Not claimed: point in time recovery, an RPO or RTO, or readiness for production.
set -eu
cd "$(git rev-parse --show-toplevel)"
DR_PROJECT=${1:?compose project name}
. scripts/dr/lib.sh

dir=.artifacts/dr/drill
rm -rf "$dir"
mkdir -p "$dir"

phase=$(dr_control GET /state recovery-operator | sed -n 's/.*"phase":"\([A-Z_]*\)".*/\1/p')
[ "$phase" = OPEN ] || dr_fail "the drill needs an open sandbox, the control plane is $phase"

sh scripts/dr/backup-coordinated.sh "$DR_PROJECT" "$dir" drill-backup-job
for db in $DR_ORDER; do [ -s "$dir/$db.dump" ] || dr_fail "no dump of $db"; done
order=$(grep -o '"name":"[a-z]*"' "$dir/manifest.json" | cut -d'"' -f4 | tr '\n' ' ')
[ "$order" = "ledger wallet transactions reconciliation " ] || dr_fail "the dump order is $order"
dr_pass "the databases were dumped in the fixed order"

# A manifest that is not the one canonical encoding is refused, however small the change. (A manifest that
# states other facts in the canonical encoding is simply another set, which nobody has verified.)
tampered=$( { cat "$dir/manifest.json"; printf ' '; } | base64 | tr -d '
')
out=$(dr_control POST /checkpoints/registrations backup-registrar "{\"manifest\":\"$tampered\"}")
echo "$out" | grep -q ' 400' || dr_fail "a manifest that is not canonical was not refused: $out"
dr_pass "a manifest that is not the one canonical encoding is refused"

encoded=$(base64 < "$dir/manifest.json" | tr -d '\n')
digest=$(cat "$dir/manifest.digest")
report=$(cat "$dir/verification-report.digest")
out=$(dr_control POST /checkpoints/registrations backup-registrar "{\"manifest\":\"$encoded\"}")
echo "$out" | grep -q ' 200' || dr_fail "the set was not registered: $out"
out=$(dr_control POST "/checkpoints/registrations/$digest/verification" backup-registrar \
  "{\"verificationReportDigest\":\"$report\",\"outcome\":\"VERIFIED\"}")
echo "$out" | grep -q ' 200' && dr_fail "the credential that registered a set also verified it: $out"
dr_pass "the credential that registers a set cannot verify it"

sh scripts/dr/register-checkpoint.sh "$DR_PROJECT" "$dir"
first=$(cat "$dir/checkpoint.sequence")
sh scripts/dr/register-checkpoint.sh "$DR_PROJECT" "$dir"
[ "$first" = "$(cat "$dir/checkpoint.sequence")" ] || dr_fail "registering the same set again changed its sequence"
dr_pass "registering the same set again changes nothing (checkpoint $first)"

before=$(dr_psql db_transactions -c "SELECT count(*) FROM money_operation")
if sh scripts/dr/restore-coordinated.sh "$DR_PROJECT" "$dir" transactions >/dev/null 2>&1; then
  dr_fail "a restore was run while the deployment was open and nobody had declared it"
fi
dr_pass "a restore is refused while the deployment is open and no incident declares it"

EBENYRA_DR_ALLOW_OPEN=yes sh scripts/dr/restore-coordinated.sh "$DR_PROJECT" "$dir" transactions >/dev/null 2>&1 \
  || dr_fail "the drill restore of the Transactions database failed"
expected=$(grep -o '{"name":"transactions"[^}]*}' "$dir/manifest.json" | sed -n 's/.*"tableFingerprint":"\([0-9a-f]*\)".*/\1/p')
actual=$(dr_fingerprint db_transactions | dr_sha256)
[ "$expected" = "$actual" ] || dr_fail "the restored Transactions database differs from the manifest"
[ "$before" = "$(dr_psql db_transactions -c "SELECT count(*) FROM money_operation")" ] || dr_fail "the operations changed"
dr_pass "the restored Transactions database is identical to the manifest"

phase=$(dr_control GET /state recovery-operator | sed -n 's/.*"phase":"\([A-Z_]*\)".*/\1/p')
[ "$phase" = OPEN ] || dr_fail "the control plane is $phase after the drill"
dr_pass "disaster-recovery drill passed: backup, verification, registration and restore (no recovery was run)"
rm -rf "$dir"
