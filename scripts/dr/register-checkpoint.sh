#!/bin/sh
# Registers a coordinated backup set with the recovery control plane, and verifies it with the other
# credential. One credential cannot do both. Registration consumes no sequence number; only the
# verification does, and it never changes the epoch. The control plane compares what the manifest
# states with its own head; it reads no dump.
#
# usage: sh scripts/dr/register-checkpoint.sh <compose project> <backup directory>
set -eu
cd "$(git rev-parse --show-toplevel)"
DR_PROJECT=${1:?compose project name}
dir=${2:?backup directory}
. scripts/dr/lib.sh

[ -f "$dir/manifest.json" ] || dr_fail "$dir has no manifest"
digest=$(dr_sha256 < "$dir/manifest.json")
[ "$digest" = "$(cat "$dir/manifest.digest")" ] || dr_fail "the manifest does not match its recorded digest"
encoded=$(base64 < "$dir/manifest.json" | tr -d '\n')
report=$(cat "$dir/verification-report.digest")

registered=$(dr_control POST /checkpoints/registrations backup-registrar "{\"manifest\":\"$encoded\"}")
echo "$registered" | grep -q ' 200' || dr_fail "the set was not registered: $registered"
verified=$(dr_control POST "/checkpoints/registrations/$digest/verification" backup-verifier \
  "{\"verificationReportDigest\":\"$report\",\"outcome\":\"VERIFIED\"}")
echo "$verified" | grep -q ' 200' || dr_fail "the set was not verified: $verified"
sequence=$(echo "$verified" | sed -n 's/.*"checkpointSequence":\([0-9]*\).*/\1/p')
[ -n "$sequence" ] || dr_fail "the control plane named no checkpoint sequence: $verified"
echo "$sequence" > "$dir/checkpoint.sequence"
dr_pass "checkpoint $sequence registered and verified for manifest $digest"
