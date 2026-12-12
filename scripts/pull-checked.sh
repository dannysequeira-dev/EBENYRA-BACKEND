#!/bin/sh
set -eu
top=$(git rev-parse --show-toplevel) || { echo "Checked pull refused: not inside a git work tree." >&2; exit 1; }
cd "$top" || { echo "Checked pull refused: cannot enter $top." >&2; exit 1; }
. ./scripts/lib/quality-evidence.sh
clean=0
qe_worktree_clean || clean=$?
[ "$clean" = 0 ] || { echo "Checked pull requires a clean worktree: $QE_REASON." >&2; exit 1; }
sh scripts/check-local.sh
git pull --ff-only
sh scripts/check-local.sh
