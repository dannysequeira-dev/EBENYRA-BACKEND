#!/bin/sh
# The independent verification of a coordinated backup set, with the verifier credential and nothing else. It does
# not read the report of the backup job. It restores every dump of the directory into scratch databases of its own,
# reads every fact again, recomputes the verification report, and attests the digest of ITS report. The control plane
# keeps the attestation only if that digest is the one the manifest states, so a set that restores to anything else
# than what the backup job said is not attested. It refuses before attesting if anything differs.
#
# usage: sh scripts/dr/verify-backup.sh <compose project> <backup directory>
set -eu
cd "$(git rev-parse --show-toplevel)"
DR_PROJECT=${1:?compose project name}
dir=${2:?backup directory}
. scripts/dr/lib.sh

manifest="$dir/manifest.json"
[ -f "$manifest" ] || dr_fail "$dir has no manifest"
digest=$(dr_sha256 < "$manifest")
[ "$digest" = "$(cat "$dir/manifest.digest")" ] || dr_fail "the manifest does not match its recorded digest"

work=$(mktemp -d)
cleanup() {
  dr_drop_scratch vfy
  dr_compose exec -T postgres sh -c 'rm -f /tmp/dr_vfy_*.dump' >/dev/null 2>&1 || :
  rm -rf "$work"
}
trap cleanup EXIT

report="$work/report.txt"
: > "$report"
for db in $DR_ORDER; do
  [ -s "$dir/$db.dump" ] || dr_fail "$dir has no dump of $db"
  expected=$(dr_manifest_field "$manifest" "$db" sha256)
  [ -n "$expected" ] || dr_fail "$db is not in the manifest"
  [ "$(dr_sha256 < "$dir/$db.dump")" = "$expected" ] || dr_fail "$db.dump does not match the digest in the manifest"
  dr_scratch_report vfy "$db" "$dir/$db.dump"
  for pair in "flyway:$R_FLYWAY" "gateEpoch:$R_GATE_EPOCH" "gatePhase:$R_GATE_PHASE" "watermark:$R_WATERMARK" "tableFingerprint:$R_TABLES"; do
    field=${pair%%:*}
    value=${pair#*:}
    [ "$(dr_manifest_field "$manifest" "$db" "$field")" = "$value" ] \
      || dr_fail "the restored copy of $db shows $field=$value and the manifest states another"
  done
  echo "$R_LINE" >> "$report"
done
dr_consistency vfy "$work" "$report"
# The scopes (ebenyra-backup/3, ADR-022): recomputed from the verifier's own scratch copies and compared with what the
# manifest states, field for field, before anything is attested. A manifest of the second format states none: it is
# verified as it always was, and the control plane reads the scopes of its set as UNKNOWN, never as an empty list.
format=$(sed -n 's/^{"format":"\([^"]*\)".*/\1/p' "$manifest")
case "$format" in
  ebenyra-backup/3)
    dr_scopes vfy "$work"
    echo "$S_REPORT" >> "$report"
    grep -qF -- ",\"expectedScopes\":$S_JSON,\"verificationReportDigest\"" "$manifest" \
      || dr_fail "the scopes of the restored copies ($S_COUNT) are not the expectedScopes that the manifest states"
    ;;
  ebenyra-backup/2)
    echo "note: a manifest of the second format states no scopes; their coverage stays unknown (UNKNOWN_LEGACY)"
    ;;
  *) dr_fail "the manifest is of an unknown format" ;;
esac
own=$(dr_sha256 < "$report")
stated=$(sed -n 's/.*"verificationReportDigest":"\([0-9a-f]*\)".*/\1/p' "$manifest")
[ "$own" = "$stated" ] || dr_fail "the verification report that this restore produces ($own) is not the one in the manifest ($stated)"

verified=$(dr_control POST "/checkpoints/registrations/$digest/verification" backup-verifier \
  "{\"verificationReportDigest\":\"$own\",\"outcome\":\"VERIFIED\"}")
echo "$verified" | grep -q ' 200' || dr_fail "the set was not verified: $verified"
sequence=$(echo "$verified" | sed -n 's/.*"checkpointSequence":\([0-9]*\).*/\1/p')
[ -n "$sequence" ] || dr_fail "the control plane named no checkpoint sequence: $verified"
echo "$sequence" > "$dir/checkpoint.sequence"
dr_pass "checkpoint $sequence verified for manifest $digest by restoring and recomputing it"
