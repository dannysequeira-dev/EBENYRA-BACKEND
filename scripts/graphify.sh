#!/bin/sh
# Optional local knowledge graph (Graphify) for code navigation. NOT a quality gate and never run by hooks.
# Usage: sh scripts/graphify.sh status|update|rebuild
#        sh scripts/graphify.sh query|explain|path|affected|god-nodes <arguments>
#   status   report whether the graph matches this worktree; writes nothing
#   update   incremental, local AST-only refresh
#   rebuild  explicit full re-scan from nothing (large refactors, scope changes, corrupt graph or cache)
# Exit codes: 0 fresh or refreshed; 1 refresh failed (previous graph restored); 2 usage or environment;
#   3 another refresh is running; 10 stale; 11 graph or Graphify absent; 12 graph invalid or contaminated.
# The query commands pass Graphify's own exit code through (3 ambiguous name, 4 no match), or 2, 11, 12 as above.
# Never passes --force to `update`, never selects an LLM backend, never labels communities, never installs.
# See docs/engineering/knowledge-graph.md.
set -eu

GRAPHIFY=${GRAPHIFY_BIN:-graphify}
# A directory of its own: Graphify always scans <output>/memory/ and reads the learned-lessons overlay next to
# graph.json, whatever the ignore rules say. Saved answers live in graphify-out/memory/, which this never reads.
OUT=graphify-out/ebenyra-code-graph
META=$OUT/.ebenyra-graph.env
BACKUP=$OUT/.ebenyra-backup
LOCK=$OUT/.ebenyra-lock
OWNS_LOCK=""

say() { printf 'graphify: %s\n' "$*"; }
die() { code=$1; shift; printf 'graphify: %s\n' "$*" >&2; exit "$code"; }

# The refresh is local AST only. Drop anything that could force an overwrite or hand a
# provider credential to the child process. GRAPHIFY_BACKEND=none is Graphify's own switch for every provider;
# removing the provider variables is defence in depth.
unset GRAPHIFY_FORCE GRAPHIFY_ALLOW_LOCAL_PROVIDERS
unset ANTHROPIC_API_KEY OPENAI_API_KEY GEMINI_API_KEY GOOGLE_API_KEY MOONSHOT_API_KEY DEEPSEEK_API_KEY
unset AZURE_OPENAI_API_KEY AZURE_OPENAI_ENDPOINT AWS_PROFILE AWS_REGION AWS_DEFAULT_REGION
unset OLLAMA_BASE_URL OLLAMA_HOST OLLAMA_API_KEY
export GRAPHIFY_OUT="$OUT" GRAPHIFY_BACKEND=none GRAPHIFY_QUERY_LOG_DISABLE=1 GRAPHIFY_VIZ_NODE_LIMIT=0 GRAPHIFY_NO_TIPS=1

usage="usage: sh scripts/graphify.sh status|update|rebuild | query|explain|path|affected|god-nodes <arguments>"
[ $# -ge 1 ] || die 2 "$usage"
action=$1
shift
case "$action" in
  status | update | rebuild) [ $# -eq 0 ] || die 2 "$usage" ;;
  query | explain | affected) case "${1:--}" in -*) die 2 "$usage" ;; esac ;;
  path)
    case "${1:--}" in -*) die 2 "$usage" ;; esac
    case "${2:--}" in -*) die 2 "$usage" ;; esac
    ;;
  god-nodes) ;;
  *) die 2 "$usage" ;;
esac
for arg in "$@"; do
  case "$arg" in --graph | --graph=*) die 2 "the script always reads $OUT/graph.json; --graph is not accepted." ;; esac
done
top=$(git rev-parse --show-toplevel) || die 2 "not inside a git work tree"
cd "$top" || die 2 "cannot enter $top"

have_graphify() { command -v "$GRAPHIFY" >/dev/null 2>&1; }
install_hint="Graphify is not on PATH. It is optional: work with normal repository search, or install it yourself (see docs/engineering/knowledge-graph.md)."
graph_loads() { "$GRAPHIFY" god-nodes --top 1 >/dev/null 2>&1; }
file_hash() { git hash-object --no-filters -- "$1"; }

# Sets S_commit, S_branch, S_worktree, S_clean, S_scope and S_version for the current repository state.
current_state() {
  S_commit=$(git rev-parse HEAD) || die 2 "cannot read HEAD"
  S_branch=$(git symbolic-ref --quiet --short HEAD) || S_branch=detached
  diff=$(git diff HEAD --binary --no-ext-diff --no-textconv) || die 2 "git diff failed"
  others=$(git -c core.quotePath=false ls-files --others --exclude-standard) || die 2 "git ls-files failed"
  hashes=""
  if [ -n "$others" ]; then
    # A nested repository is listed as "dir/" and cannot be hashed; its name still enters the fingerprint.
    hashes=$(printf '%s\n' "$others" | sed '/\/$/d' | git hash-object --stdin-paths) || die 2 "git hash-object failed"
  fi
  if [ -z "$diff" ] && [ -z "$others" ]; then S_clean=yes; else S_clean=no; fi
  S_worktree=$(printf '%s\n%s\n%s\n' "$diff" "$others" "$hashes" | git hash-object --stdin) || die 2 "git hash-object failed"
  S_scope=$(for f in .graphifyignore .graphifyrc; do [ ! -f "$f" ] || { echo "== $f"; cat "$f"; }; done | git hash-object --stdin) ||
    die 2 "cannot hash the extraction scope"
  S_version=$("$GRAPHIFY" --version 2>/dev/null) || die 11 "'$GRAPHIFY --version' failed; the installation is unusable."
}

# Graphify remembers --no-gitignore and --exclude from a manual run and reapplies them to later runs.
widened_scope() {
  [ -f "$OUT/.graphify_build.json" ] && grep -Eq '"gitignore": *false|"excludes": *\[ *"' "$OUT/.graphify_build.json"
}

# Graphify reads these from its output directory and merges them into the graph or into answers. Nothing here
# writes them, so their presence means someone else did: refuse, and leave them for their owner to move.
refuse_derived() {
  for derived in "$OUT/memory" "$OUT/reflections" "$OUT/.graphify_learning.json"; do
    [ ! -e "$derived" ] || die 12 "derived content in the graph directory: $derived. Move it out, then run: sh scripts/graphify.sh rebuild"
  done
}

meta() { sed -n "s/^$1=//p" "$META" | head -n 1; }

status() {
  have_graphify || { say "ABSENT: $install_hint"; exit 11; }
  [ -f "$OUT/graph.json" ] || { say "ABSENT: no graph. Build it with: sh scripts/graphify.sh update"; exit 11; }
  refuse_derived
  current_state
  recorded=""
  [ ! -f "$META" ] || recorded=$(meta graph_hash)
  if [ -z "$recorded" ] || [ "$recorded" != "$(file_hash "$OUT/graph.json")" ]; then
    graph_loads || { say "INVALID: $OUT/graph.json cannot be loaded. Run: sh scripts/graphify.sh rebuild"; exit 12; }
    say "STALE: no refresh record matches this graph (built outside this script, or a refresh did not finish)."
    exit 10
  fi
  reasons=""
  [ "$(meta commit)" = "$S_commit" ] || reasons="$reasons commit"
  [ "$(meta branch)" = "$S_branch" ] || reasons="$reasons branch"
  [ "$(meta worktree_hash)" = "$S_worktree" ] || reasons="$reasons worktree"
  [ "$(meta scope_hash)" = "$S_scope" ] || reasons="$reasons extraction-scope"
  [ "$(meta graphify_version)" = "$S_version" ] || reasons="$reasons graphify-version"
  if widened_scope; then reasons="$reasons saved-build-settings"; fi
  if [ -n "$reasons" ]; then
    case "$reasons" in *extraction-scope* | *graphify-version* | *saved-build-settings*) next=rebuild ;; *) next=update ;; esac
    say "STALE: changed since the last refresh:$reasons. Run: sh scripts/graphify.sh $next"
    exit 10
  fi
  say "FRESH: commit $S_commit on $S_branch, refreshed $(meta completed_at), last refresh code-only (Markdown is not extracted)."
  [ "$S_clean" = yes ] || say "note: the graph includes uncommitted changes."
}

release_lock() {
  [ -n "$OWNS_LOCK" ] || return 0
  rm -f "$LOCK/pid"
  rmdir "$LOCK" 2>/dev/null || :
  OWNS_LOCK=""
}

take_lock() {
  mkdir -p "$OUT" || die 2 "cannot create $OUT"
  if ! mkdir "$LOCK" 2>/dev/null; then
    other=$(cat "$LOCK/pid" 2>/dev/null || :)
    if [ -n "$other" ] && kill -0 "$other" 2>/dev/null; then die 3 "another refresh (pid $other) is running."; fi
    # An empty lock may belong to a process that has not written its pid yet.
    if [ -z "$other" ]; then die 3 "the lock $LOCK has no owner; remove the directory if no refresh is running."; fi
    say "reclaiming the stale lock of pid $other"
    mv "$LOCK" "$LOCK.stale.$$" 2>/dev/null || die 3 "could not take the lock; retry."
    if [ "$(cat "$LOCK.stale.$$/pid" 2>/dev/null || :)" != "$other" ]; then
      mv "$LOCK.stale.$$" "$LOCK" 2>/dev/null || :
      die 3 "another refresh took the lock; retry."
    fi
    rm -rf "$LOCK.stale.$$"
    mkdir "$LOCK" 2>/dev/null || die 3 "could not take the lock; retry."
  fi
  OWNS_LOCK=1
  echo $$ >"$LOCK/pid"
}

# Restores the files saved before the last refresh. Only a complete backup may replace current files.
restore() {
  if [ -f "$BACKUP/.complete" ]; then
    find "$OUT" -maxdepth 1 -type f -exec rm -f {} +
    for f in "$BACKUP"/* "$BACKUP"/.[!.]*; do
      [ -f "$f" ] || continue
      case "$f" in */.complete) ;; *) cp -p "$f" "$OUT/" || return 1 ;; esac
    done
    if [ -d "$BACKUP/cache" ]; then
      rm -rf "$OUT/cache"
      mv "$BACKUP/cache" "$OUT/cache" || return 1
    fi
  fi
  rm -rf "$BACKUP"
}

backup() {
  rm -rf "$BACKUP"
  mkdir "$BACKUP" || die 2 "cannot create $BACKUP"
  for f in "$OUT"/* "$OUT"/.[!.]*; do
    [ ! -f "$f" ] || cp -p "$f" "$BACKUP/" || die 2 "cannot back up $f"
  done
  : >"$BACKUP/.complete"
}

IN_REFRESH=""
on_exit() {
  code=$?
  trap - EXIT
  trap '' INT TERM HUP # a second signal must not leave a half-restored directory
  if [ -n "$IN_REFRESH" ]; then
    restore || printf 'graphify: restore failed; the backup is in %s\n' "$BACKUP" >&2
    [ "$code" -ne 0 ] || code=1
  fi
  release_lock
  exit "$code"
}

run() {
  log=$("$GRAPHIFY" "$@" 2>&1) || {
    printf '%s\n' "$log" | tail -n 15 >&2
    die 1 "'graphify $*' failed; restoring the previous graph. If it refused a smaller graph after deletions, run: sh scripts/graphify.sh rebuild"
  }
}

refresh() {
  have_graphify || die 11 "$install_hint"
  refuse_derived
  trap on_exit EXIT
  trap 'exit 130' INT
  trap 'exit 143' TERM
  trap 'exit 129' HUP
  take_lock
  if [ -d "$BACKUP" ]; then
    say "recovering from an interrupted refresh"
    restore || die 1 "restore failed; inspect $BACKUP"
  fi
  # Captured before extraction: a file edited while it runs leaves the graph STALE, not FRESH.
  current_state
  backup
  IN_REFRESH=1
  rm -f "$META"
  if [ "$action" = update ] && widened_scope; then
    die 1 "saved build settings widen the extraction scope; run: sh scripts/graphify.sh rebuild"
  fi
  if [ "$action" = update ] && [ -f "$OUT/graph.json" ]; then
    run update .
  else
    # `extract` merges into an existing graph even with --force, so a corrupt one would block the rebuild.
    # The backup taken above still holds both files if anything below fails.
    # Saved build settings and community labels are reapplied if left in place, so they go too.
    [ ! -d "$OUT/cache" ] || mv "$OUT/cache" "$BACKUP/cache"
    rm -f "$OUT/graph.json" "$OUT/manifest.json" "$OUT/.graphify_build.json" "$OUT/.graphify_build_state.json" \
      "$OUT"/.graphify_labels.json*
    run extract . --code-only --force
    run cluster-only . --no-label --no-viz
  fi
  if [ ! -f "$OUT/graph.json" ] || ! graph_loads; then die 1 "the refresh produced no loadable graph; restoring the previous one."; fi
  {
    echo "commit=$S_commit"
    echo "branch=$S_branch"
    echo "worktree_hash=$S_worktree"
    echo "scope_hash=$S_scope"
    echo "graphify_version=$S_version"
    echo "mode=code-only"
    echo "graph_hash=$(file_hash "$OUT/graph.json")"
    echo "completed_at=$(date -u '+%Y-%m-%dT%H:%M:%SZ')"
  } >"$META.tmp"
  mv "$META.tmp" "$META"
  IN_REFRESH=""
  rm -rf "$BACKUP"
  say "refreshed for commit $S_commit ($action)."
}

# Runs a query command against this graph. STALE answers with a warning on stderr; ABSENT and INVALID refuse.
ask() {
  rc=0
  note=$( (status) 2>&1) || rc=$?
  case "$rc" in
    0) ;;
    10) printf '%s\n' "$note" >&2 ;;
    *) printf '%s\n' "$note" >&2; exit "$rc" ;;
  esac
  exec "$GRAPHIFY" "$action" "$@" --graph "$OUT/graph.json"
}

case "$action" in
  status) status ;;
  update | rebuild) refresh ;;
  *) ask "$@" ;;
esac
