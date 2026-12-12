#!/bin/sh
set -eu
cd "$(git rev-parse --show-toplevel)"
[ -z "$(git status --porcelain --untracked-files=all)" ] || { echo "Checked pull requires clean worktree." >&2; exit 1; }
sh scripts/check-local.sh
git pull --ff-only
sh scripts/check-local.sh
