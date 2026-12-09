#!/bin/sh
# The disaster-recovery drill of the local sandbox. It runs the real scripts against a running, open
# sandbox: a coordinated backup; a tampered manifest, a registrar that tries to verify, and a verifier that
# attests another report (each refused with its own code); registration; independent verification by restoring and
# recomputing, which refuses a dump that was changed; an idempotent second registration; refused restores (open
# deployment, a set that is not the registered checkpoint, ALLOW_OPEN outside the sandbox); and a restore of the
# Transactions database, in which the restore script shows, before it replaces the database, that the restored copy has the
# data, function and trigger definitions, privileges and sequence positions that the manifest states (the live database is not
# compared afterwards: the services write to their gate when they start).
#
# It does not run a recovery: no incident, no approvals and no reopening (those need the signing keys of
# the two authorities, which this script never holds). Run it with `sh scripts/dr/dr-drill.sh <project>`
# against a sandbox that the image gate has opened; check-images.sh does. On any exit the dumps are removed.
#
# Not claimed: point in time recovery, an RPO or RTO, readiness for production, or that nothing outside what the
# fingerprint covers differs after a restore.
set -eu
cd "$(git rev-parse --show-toplevel)"
DR_PROJECT=${1:?compose project name}
. scripts/dr/lib.sh

dir=.artifacts/dr/drill
copy=.artifacts/dr/drill-tampered
cleanup() { rm -rf "$dir" "$copy" "$copy.scopes"; }
trap cleanup EXIT
cleanup
mkdir -p "$dir"

# Checks the status code and the error code of a response of dr_control, or fails. A code of - means that the answer
# carries none: the control plane answers 403 without a body.
expect_refusal() {
  out=$1
  status=$2
  code=$3
  what=$4
  echo "$out" | grep -q " $status " || dr_fail "$what: expected status $status: $out"
  [ "$code" = - ] || echo "$out" | grep -q "\"code\":\"$code\"" || dr_fail "$what: expected the code $code: $out"
}

phase=$(dr_control GET /state recovery-operator | sed -n 's/.*"phase":"\([A-Z_]*\)".*/\1/p')
[ "$phase" = OPEN ] || dr_fail "the drill needs an open sandbox, the control plane is $phase"

sh scripts/dr/backup-coordinated.sh "$DR_PROJECT" "$dir" drill-backup-job
for db in $DR_ORDER; do [ -s "$dir/$db.dump" ] || dr_fail "no dump of $db"; done
order=$(sed -n 's/.*"databases":\[\(.*\)\],"consistency".*/\1/p' "$dir/manifest.json" | grep -o '"name":"[a-z]*"' | cut -d'"' -f4 | tr '\n' ' ')
grep -q '^{"format":"ebenyra-backup/3"' "$dir/manifest.json" || dr_fail "the backup did not write an ebenyra-backup/3 manifest"
[ "$order" = "ledger wallet transactions reconciliation " ] || dr_fail "the dump order is $order"
dr_pass "the databases were dumped in the fixed order"

# A name that is not safe to put into a manifest is refused before anything is written.
if sh scripts/dr/backup-coordinated.sh "$DR_PROJECT" "$dir.refused" 'bad"name' >/dev/null 2>&1; then
  rm -rf "$dir.refused"
  dr_fail "a creator name with a quote was accepted"
fi
rm -rf "$dir.refused"
dr_pass "a name that would need escaping in the manifest is refused"

# A manifest that is not the one canonical encoding is refused, however small the change. (A manifest that
# states other facts in the canonical encoding is simply another set, which nobody has verified.)
tampered=$( { cat "$dir/manifest.json"; printf ' '; } | base64 | tr -d '
')
out=$(dr_control POST /checkpoints/registrations backup-registrar "{\"manifest\":\"$tampered\"}")
expect_refusal "$out" 400 MALFORMED_MANIFEST "a manifest that is not canonical"
dr_pass "a manifest that is not the one canonical encoding is refused (MALFORMED_MANIFEST)"

sh scripts/dr/register-checkpoint.sh "$DR_PROJECT" "$dir"
digest=$(cat "$dir/manifest.digest")
report=$(sha256sum "$dir/verification-report.txt" | cut -d' ' -f1)

out=$(dr_control POST "/checkpoints/registrations/$digest/verification" backup-registrar \
  "{\"verificationReportDigest\":\"$report\",\"outcome\":\"VERIFIED\"}")
expect_refusal "$out" 403 - "the registrar verifying its own set"
dr_pass "the credential that registers a set cannot verify it (403, which carries no code)"

# The verifier attests a report that is not the one of the manifest: the control plane refuses.
other=$(printf 'another report' | sha256sum | cut -d' ' -f1)
out=$(dr_control POST "/checkpoints/registrations/$digest/verification" backup-verifier \
  "{\"verificationReportDigest\":\"$other\",\"outcome\":\"VERIFIED\"}")
expect_refusal "$out" 409 VERIFICATION_MISMATCH "an attestation of another report"
dr_pass "an attestation of a report that differs from the manifest is refused (VERIFICATION_MISMATCH)"

# A dump that was changed after the backup is not verified: the independent restore does not match the manifest.
mkdir -p "$copy"
cp "$dir"/* "$copy"/
printf 'x' >> "$copy/ledger.dump"
if sh scripts/dr/verify-backup.sh "$DR_PROJECT" "$copy" >/dev/null 2>&1; then
  dr_fail "a set with a changed dump was verified"
fi
dr_pass "a set whose dump was changed after the backup is not verified"

# A manifest whose scope list is not what the restored copies hold is not verified (ADR-022). The tampered manifest is
# given its own recorded digest, so that nothing but the scopes can be the reason. This proves the verifier compares
# the scopes; it does not show that the scope list of an honest set is complete beyond the tables of scopes.sql.
mkdir -p "$copy.scopes"
cp "$dir"/* "$copy.scopes"/
sed 's/"scopes":\[/"scopes":["00000000-0000-4000-8000-000000000000.00000000-0000-4000-8000-000000000001",/' \
  "$dir/manifest.json" > "$copy.scopes/manifest.json"
dr_sha256 < "$copy.scopes/manifest.json" > "$copy.scopes/manifest.digest"
refused=$(sh scripts/dr/verify-backup.sh "$DR_PROJECT" "$copy.scopes" 2>&1) && dr_fail "a set with another scope list was verified"
echo "$refused" | grep -q 'not the expectedScopes that the manifest states' \
  || dr_fail "the set with another scope list was refused for another reason: $refused"
rm -rf "$copy.scopes"
dr_pass "a set whose scope list is not what its restored copies hold is not verified (expectedScopes recomputed)"

sh scripts/dr/verify-backup.sh "$DR_PROJECT" "$dir"
first=$(cat "$dir/checkpoint.sequence")
sh scripts/dr/register-checkpoint.sh "$DR_PROJECT" "$dir"
sh scripts/dr/verify-backup.sh "$DR_PROJECT" "$dir"
[ "$first" = "$(cat "$dir/checkpoint.sequence")" ] || dr_fail "registering and verifying the same set again changed its sequence"
dr_pass "registering and verifying the same set again changes nothing (checkpoint $first)"

before=$(dr_psql_as transactions_ro db_transactions -c "SELECT count(*) FROM money_operation")
if sh scripts/dr/restore-coordinated.sh "$DR_PROJECT" "$dir" "$first" transactions >/dev/null 2>&1; then
  dr_fail "a restore was run while the deployment was open and nobody had declared it"
fi
dr_pass "a restore is refused while the deployment is open and no incident declares it"

# A set that is not the registered checkpoint is refused, with the drill switch on.
if EBENYRA_DR_ALLOW_OPEN=yes sh scripts/dr/restore-coordinated.sh "$DR_PROJECT" "$dir" 999 transactions >/dev/null 2>&1; then
  dr_fail "a restore was run for a checkpoint that was never registered"
fi
mkdir -p "$copy.other"
cp "$dir"/* "$copy.other"/
printf ' ' >> "$copy.other/manifest.json"
dr_sha256 < "$copy.other/manifest.json" > "$copy.other/manifest.digest"
if EBENYRA_DR_ALLOW_OPEN=yes sh scripts/dr/restore-coordinated.sh "$DR_PROJECT" "$copy.other" "$first" transactions >/dev/null 2>&1; then
  rm -rf "$copy.other"
  dr_fail "a restore was run from a set that is not the registered checkpoint"
fi
rm -rf "$copy.other"
dr_pass "a restore of a set that is not the registered checkpoint is refused"

# The drill switch is for the sandbox only.
if EBENYRA_DR_ALLOW_OPEN=yes DR_DEPLOYMENT=another-deployment sh scripts/dr/restore-coordinated.sh "$DR_PROJECT" "$dir" "$first" transactions >/dev/null 2>&1; then
  dr_fail "the drill switch was accepted outside the sandbox"
fi
dr_pass "the drill switch is refused outside the sandbox"
[ "$before" = "$(dr_psql_as transactions_ro db_transactions -c "SELECT count(*) FROM money_operation")" ] || dr_fail "a refused restore changed the data"

restored=$(EBENYRA_DR_ALLOW_OPEN=yes sh scripts/dr/restore-coordinated.sh "$DR_PROJECT" "$dir" "$first" transactions 2>&1) \
  || dr_fail "the drill restore of the Transactions database failed: $restored"
echo "$restored" | grep -q 'restored db_transactions from .*, checked against the manifest first' \
  || dr_fail "the restore did not report that it checked the restored copy against the manifest: $restored"
[ "$before" = "$(dr_psql_as transactions_ro db_transactions -c "SELECT count(*) FROM money_operation")" ] || dr_fail "the operations changed"
dr_pass "the Transactions database was restored after its restored copy showed the data, function and trigger definitions, privileges and sequence positions of the manifest"

phase=$(dr_control GET /state recovery-operator | sed -n 's/.*"phase":"\([A-Z_]*\)".*/\1/p')
[ "$phase" = OPEN ] || dr_fail "the control plane is $phase after the drill"
dr_pass "disaster-recovery drill passed: backup, independent verification, registration and restore (no recovery was run)"
