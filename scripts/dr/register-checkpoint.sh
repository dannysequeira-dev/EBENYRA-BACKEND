#!/bin/sh
# Registers a coordinated backup set with the recovery control plane, with the registrar credential. It does not
# verify the set: that is verify-backup.sh, with another credential, which restores the dumps and recomputes what the
# manifest states. The control plane compares what the manifest states with its own head; it reads no dump.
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

registered=$(dr_control POST /checkpoints/registrations backup-registrar "{\"manifest\":\"$encoded\"}")
echo "$registered" | grep -q ' 200' || dr_fail "the set was not registered: $registered"
dr_pass "manifest $digest registered with the control plane (pending until a verifier decides it, or already decided)"
