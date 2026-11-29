#!/bin/sh
set -eu
cd "$(git rev-parse --show-toplevel)"
current=$(git config --get core.hooksPath || :)
case "$current" in ""|.githooks) git config --local core.hooksPath .githooks;; *) echo "Existing hooksPath=$current; reconcile manually." >&2; exit 1;; esac
echo "Hooks installed. Use sh scripts/pull-checked.sh for pulls."
