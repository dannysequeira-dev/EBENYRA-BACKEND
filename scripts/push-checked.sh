#!/bin/sh
# Checked publication. Usage: sh scripts/push-checked.sh [<remote> [<branch>]]
#
# Runs the Local Quality Gate and the Image Gate to completion BEFORE git opens a connection, records evidence
# bound to the exact commit and tree, then pushes that commit. The pre-push hook only verifies the evidence, so
# the transport is never idle for the length of a gate (an idle SSH session is dropped, and git then dies with
# SIGPIPE, exit 141, after a successful gate). Exit codes of the gates and of git are passed through unchanged.
# See docs/engineering/local-quality.md.
RC=1
CHILD=""
LOCK=""

say() { printf 'push-checked: %s\n' "$*" >&2; }
die() { RC=$1; shift; say "$*"; exit "$RC"; }

release_lock() {
  [ -n "$LOCK" ] || return 0
  if [ "$(cat "$LOCK/pid" 2>/dev/null || :)" != "$$" ]; then LOCK=""; return 0; fi
  rm -f "$LOCK/pid" 2>/dev/null
  rmdir "$LOCK" 2>/dev/null || say "warning: could not remove the lock $LOCK"
  LOCK=""
  return 0
}
# The first failure wins: a failing cleanup never replaces RC.
on_exit() { code=$RC; trap - EXIT; release_lock; exit "$code"; }
on_signal() {
  RC=$1
  # Ignore further signals while stopping: a closed output stream makes the message below raise SIGPIPE again,
  # and a handler interrupted by itself would leave the lock and the gate behind.
  trap '' INT TERM HUP PIPE
  say "interrupted (exit $RC); stopping the gate's shell (containers it started are removed by the next gate run)"
  if [ -n "$CHILD" ]; then
    kill -TERM "$CHILD" 2>/dev/null
    wait "$CHILD" 2>/dev/null
  fi
  exit "$RC"
}
trap on_exit EXIT
trap 'on_signal 130' INT
trap 'on_signal 143' TERM
trap 'on_signal 129' HUP
trap 'on_signal 141' PIPE

[ $# -le 2 ] || die 2 "usage: sh scripts/push-checked.sh [<remote> [<branch>]]"
remote=${1:-origin}
case "$remote" in -*) die 2 "the remote '$remote' must not start with '-'." ;; esac
top=$(git rev-parse --show-toplevel) || die 2 "not inside a git work tree"
cd "$top" || die 2 "cannot enter $top"
[ -r scripts/lib/quality-evidence.sh ] || die 2 "scripts/lib/quality-evidence.sh is missing"
. ./scripts/lib/quality-evidence.sh

# The pre-push hook is what verifies a plain git push: it is a prerequisite, not a warning. Nothing is installed
# or changed here.
qe_hooks_installed || die 2 "$QE_REASON."
branch=$(git symbolic-ref --quiet --short HEAD) || die 2 "HEAD is detached; check out the branch to publish."
[ -z "${2:-}" ] || [ "$2" = "$branch" ] || die 2 "the branch argument '$2' is not the checked-out branch '$branch'."

root=$(qe_root) || die 2 "no git directory"
mkdir -p "$root" || die 2 "cannot create $root"
if ! mkdir "$root/lock" 2>/dev/null; then
  other=$(cat "$root/lock/pid" 2>/dev/null || :)
  if [ -z "$other" ]; then sleep 3; other=$(cat "$root/lock/pid" 2>/dev/null || :); fi
  if [ -n "$other" ] && kill -0 "$other" 2>/dev/null; then
    die 3 "another checked publication (pid $other) is running in this clone."
  fi
  say "reclaiming a stale lock (pid ${other:-unknown} is not running)"
  if [ "$(cat "$root/lock/pid" 2>/dev/null || :)" = "$other" ]; then
    rm -f "$root/lock/pid"
    rmdir "$root/lock" 2>/dev/null
  fi
  mkdir "$root/lock" 2>/dev/null || die 3 "could not take the lock; retry."
fi
# Owned from here on: the lock is released only if it still holds this pid.
LOCK="$root/lock"
echo $$ > "$LOCK/pid" || die 3 "could not write the lock owner."

qe_worktree_clean
st=$?
[ "$st" = 0 ] || die 2 "$QE_REASON."
C=$(git rev-parse HEAD) || die 2 "cannot read HEAD"
T=$(git rev-parse 'HEAD^{tree}') || die 2 "cannot read the tree of HEAD"

qe_hidden_changes
st=$?
[ "$st" = 0 ] || die 2 "$QE_REASON."

run_gate() {
  say "running $1 for commit $C"
  sh "scripts/$1" &
  CHILD=$!
  wait "$CHILD"
  _st=$?
  CHILD=""
  return "$_st"
}

if qe_verify "$C" "$T"; then
  say "valid validation evidence exists for $C; the gates are not run again."
else
  say "gates required: $QE_REASON"
  qe_gate_environment || die 2 "$QE_REASON."
  qe_remove "$C"
  run_gate check-local.sh
  st=$?
  [ "$st" = 0 ] || die "$st" "Local Quality Gate FAILED with exit $st ($(qe_rc_name "$st")). Nothing was pushed."
  run_gate check-images.sh
  st=$?
  [ "$st" = 0 ] || die "$st" "Image Gate FAILED with exit $st ($(qe_rc_name "$st")). Nothing was pushed."
  [ "$(git rev-parse HEAD)" = "$C" ] || die 4 "HEAD moved while the gates ran; the validation does not describe it. Nothing was pushed."
  [ "$(git rev-parse 'HEAD^{tree}')" = "$T" ] || die 4 "the tree changed while the gates ran. Nothing was pushed."
  qe_worktree_clean
  st=$?
  [ "$st" = 0 ] || die 4 "$QE_REASON (checked after the gates ran). Nothing was pushed."
  qe_hidden_changes
  st=$?
  [ "$st" = 0 ] || die 4 "$QE_REASON (checked after the gates ran). Nothing was pushed."
  qe_write "$C" "$T" 0 0 || die 5 "could not record the validation evidence. Nothing was pushed."
  qe_verify "$C" "$T" || die 5 "the evidence just written does not verify: $QE_REASON. Nothing was pushed."
  say "both gates passed for $C; evidence recorded."
fi
# Evidence never leaves the clone: print it so that it can be pasted into the PR description or the progress log.
say "evidence for review:"
sed 's/^/    /' "$(qe_root)/evidence/$C" >&2

say "pushing $C to $remote refs/heads/$branch"
git push "$remote" "$C:refs/heads/$branch"
RC=$?
if [ "$RC" = 0 ]; then
  say "published $C."
else
  say "git push exited $RC ($(qe_rc_name "$RC")). The evidence is kept: run the same command again to push without re-running the gates."
fi
exit "$RC"
