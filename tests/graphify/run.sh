#!/bin/sh
# Regression suite for scripts/graphify.sh. Every case runs in a disposable repository with a stub `graphify`,
# so it needs no Graphify installation and tests control flow only. Usage: sh tests/graphify/run.sh
# Exit 0 only when every case passed.

unset GIT_DIR GIT_WORK_TREE GIT_INDEX_FILE GIT_PREFIX GIT_OBJECT_DIRECTORY GIT_ALTERNATE_OBJECT_DIRECTORIES GIT_COMMON_DIR
export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null

REPO=$(cd "$(dirname "$0")/../.." && pwd)
TMP=$(mktemp -d) || exit 2
PASS=0
FAILED=0
trap 'rm -rf "$TMP"' EXIT

ok() { PASS=$((PASS + 1)); echo "ok - $1"; }
bad() { FAILED=$((FAILED + 1)); echo "not ok - $1" >&2; }
check_eq() { if [ "$2" = "$3" ]; then ok "$1"; else bad "$1 (expected '$3', got '$2'; output: $(tr '\n' '|' <"$FX/out" | cut -c1-300))"; fi; }
out_has() { if grep -q -- "$2" "$FX/out"; then ok "$1"; else bad "$1 (output lacks '$2': $(tr '\n' '|' <"$FX/out" | cut -c1-300))"; fi; }

# The stub keeps its behaviour in $FX, outside the work tree: `version`, `fail` (command to fail) and `hang`.
cat >"$TMP/graphify" <<'EOF'
#!/bin/sh
echo "$*" >>"$FX/calls"
[ "${GRAPHIFY_BACKEND:-}" = none ] || echo backend >>"$FX/leak"
[ "${ANTHROPIC_API_KEY:-}${OPENAI_API_KEY:-}${GRAPHIFY_FORCE:-}" = "" ] || echo leak >>"$FX/leak"
case "$1" in
  --version) cat "$FX/version"; exit 0 ;;
  god-nodes) grep -q corrupt graphify-out/graph.json && exit 1; exit 0 ;;
esac
if [ -f "$FX/fail" ] && [ "$(cat "$FX/fail")" = "$1" ]; then
  echo partial-corrupt >graphify-out/graph.json
  echo "stub failure"
  exit 1
fi
if [ -f "$FX/hang" ]; then
  echo partial-corrupt >graphify-out/graph.json
  kill -TERM "$(cat graphify-out/.ebenyra-lock/pid)"
  exit 0
fi
# Like the real CLI, `update` and `extract` merge into an existing graph and refuse a corrupt one.
case "$1" in
  update | extract) if grep -q corrupt graphify-out/graph.json 2>/dev/null; then exit 1; fi; n=$(cat "$FX/builds"); echo $((n + 1)) >"$FX/builds"; echo "graph $n" >graphify-out/graph.json ;;
esac
exit 0
EOF
chmod +x "$TMP/graphify"

new_fixture() {
  FX=$(mktemp -d "$TMP/fx.XXXXXX")
  export FX
  W=$FX/work
  git init -q -b main "$W"
  echo 1 >"$FX/builds"
  echo "graphify 0.9.119" >"$FX/version"
  : >"$FX/calls"
  (
    cd "$W" || exit 1
    git config user.email test@example.invalid
    git config user.name "Graph Test"
    git config core.autocrlf false
    git config commit.gpgsign false
    mkdir scripts
    cp "$REPO/scripts/graphify.sh" scripts/graphify.sh
    echo graphify-out/ >.gitignore
    echo '/*' >.graphifyignore
    echo one >a
    git add -A && git commit -q -m one
  ) || { echo "fixture setup failed" >&2; exit 2; }
}
# gf <action>: output in $FX/out, exit code in RC.
gf() { (cd "$W" && GRAPHIFY_BIN="${BIN:-$TMP/graphify}" sh scripts/graphify.sh "$@") >"$FX/out" 2>&1; RC=$?; }
graph() { cat "$W/graphify-out/graph.json" 2>/dev/null || echo none; }
exists() { if [ -e "$W/$1" ]; then echo yes; else echo no; fi; }

new_fixture
BIN="$TMP/does-not-exist"
gf status; check_eq "graphify absent: status" "$RC" 11
gf update; check_eq "graphify absent: update" "$RC" 11
out_has "graphify absent: says it is optional" "optional"
BIN=""

new_fixture
gf status; check_eq "graph absent" "$RC" 11
check_eq "status writes nothing" "$(exists graphify-out)" no
gf bogus; check_eq "unknown action" "$RC" 2

gf update; check_eq "first update builds" "$RC" 0
out_has "first build is reported" "refreshed for commit"
gf status; check_eq "fresh after update" "$RC" 0
check_eq "no lock left" "$(exists graphify-out/.ebenyra-lock)" no
check_eq "no backup left" "$(exists graphify-out/.ebenyra-backup)" no
check_eq "worktree stays clean" "$(git -C "$W" status --porcelain)" ""

echo two >"$W/a"
gf status; check_eq "stale on modified file" "$RC" 10
out_has "reason names the worktree" "worktree"
gf update; gf status; check_eq "fresh on a modified worktree once rebuilt" "$RC" 0
out_has "uncommitted changes are disclosed" "uncommitted changes"
echo three >"$W/a"
gf status; check_eq "stale on a second edit of the same file" "$RC" 10
git -C "$W" commit -qam two
gf status; check_eq "stale on new commit" "$RC" 10
out_has "reason names the commit" "commit"

gf update; echo new >"$W/untracked"
gf status; check_eq "stale on untracked file" "$RC" 10
rm "$W/untracked"

git -C "$W" switch -q -c other
gf status; check_eq "stale on branch switch" "$RC" 10
out_has "reason names the branch" "branch"
git -C "$W" switch -q main

gf update; echo '!/a' >>"$W/.graphifyignore"
gf status; check_eq "stale on scope change" "$RC" 10
out_has "reason names the scope" "extraction-scope"

gf update; echo "graphify 9.9.9" >"$FX/version"
gf status; check_eq "stale on version change" "$RC" 10
out_has "reason names the version" "graphify-version"

gf update; echo tampered >"$W/graphify-out/graph.json"
gf status; check_eq "stale when the graph changed outside the script" "$RC" 10
echo corrupt >"$W/graphify-out/graph.json"
gf status; check_eq "invalid graph" "$RC" 12
gf rebuild; check_eq "rebuild recovers a corrupt graph" "$RC" 0
gf status; check_eq "fresh after recovery" "$RC" 0

new_fixture
gf update; before=$(graph)
echo update >"$FX/fail"
gf update; check_eq "failed update" "$RC" 1
check_eq "failed update restores the graph" "$(graph)" "$before"
check_eq "failed update keeps the previous record" "$(exists graphify-out/.ebenyra-graph.env)" yes
check_eq "failed update releases the lock" "$(exists graphify-out/.ebenyra-lock)" no
rm "$FX/fail"
echo cluster-only >"$FX/fail"
gf rebuild; check_eq "failed rebuild" "$RC" 1
check_eq "failed rebuild restores the graph" "$(graph)" "$before"
rm "$FX/fail"
gf rebuild; check_eq "rebuild" "$RC" 0

mkdir -p "$W/graphify-out/cache"; echo kept >"$W/graphify-out/cache/entry"
echo extract >"$FX/fail"
gf rebuild; check_eq "failed rebuild keeps the cache" "$(cat "$W/graphify-out/cache/entry" 2>/dev/null)" kept
rm "$FX/fail"

echo '{"gitignore": false}' >"$W/graphify-out/.graphify_build.json"
gf status; check_eq "saved --no-gitignore is stale" "$RC" 10
out_has "it asks for a rebuild" "rebuild"
gf update; check_eq "update refuses saved --no-gitignore" "$RC" 1
gf rebuild; check_eq "rebuild drops the saved settings" "$RC" 0
check_eq "settings are gone" "$(exists graphify-out/.graphify_build.json)" no

before=$(graph)
: >"$FX/hang"
gf update; check_eq "terminated refresh" "$RC" 143
check_eq "terminated refresh restores the graph" "$(graph)" "$before"
rm "$FX/hang"

# A refresh killed without running its trap leaves a backup, a dead lock and no record.
mkdir "$W/graphify-out/.ebenyra-backup" "$W/graphify-out/.ebenyra-lock"
cp "$W/graphify-out/graph.json" "$W/graphify-out/.ebenyra-backup/graph.json"
: >"$W/graphify-out/.ebenyra-backup/.complete"
echo 999999 >"$W/graphify-out/.ebenyra-lock/pid"
rm "$W/graphify-out/.ebenyra-graph.env"
echo partial-corrupt >"$W/graphify-out/graph.json"
gf status; check_eq "killed refresh is never fresh" "$RC" 12
gf update; check_eq "next refresh recovers" "$RC" 0
out_has "recovery is reported" "recovering"

mkdir "$W/graphify-out/.ebenyra-lock"
echo $$ >"$W/graphify-out/.ebenyra-lock/pid"
gf update; check_eq "live lock is respected" "$RC" 3
check_eq "foreign lock is kept" "$(exists graphify-out/.ebenyra-lock)" yes
rm -r "$W/graphify-out/.ebenyra-lock"

: >"$FX/calls"
ANTHROPIC_API_KEY=synthetic OPENAI_API_KEY=synthetic GRAPHIFY_FORCE=1
export ANTHROPIC_API_KEY OPENAI_API_KEY GRAPHIFY_FORCE
gf update; gf rebuild
unset ANTHROPIC_API_KEY OPENAI_API_KEY GRAPHIFY_FORCE
check_eq "no provider key or force flag reaches graphify" "$(exists ../leak)" no
check_eq "no backend, labelling, hooks or global graph" \
  "$(grep -cE -e '--backend|--global|--postgres|^label|^hook|^install' "$FX/calls")" 0
check_eq "update never forces" "$(grep -c '^update .*--force' "$FX/calls")" 0
check_eq "rebuild is code-only" "$(grep -c '^extract . --code-only --force$' "$FX/calls")" 1

echo "graphify tests: $PASS passed, $FAILED failed"
[ "$FAILED" = 0 ]
