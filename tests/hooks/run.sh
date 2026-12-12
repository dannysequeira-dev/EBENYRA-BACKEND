#!/bin/sh
# Regression suite for the checked-publication workflow: .githooks/pre-push, scripts/push-checked.sh and
# scripts/lib/quality-evidence.sh. Every case runs in a disposable repository with a local bare remote and stub gates
# (control flow and Git transport only: the real gates are exercised by scripts/check-local.sh and check-images.sh).
# The production scripts are copied into each fixture, never edited. Usage: sh tests/hooks/run.sh
# Exit 0 only when every case passed.

# A hook runs with GIT_DIR and friends set; they would redirect every git command of the fixtures.
unset GIT_DIR GIT_WORK_TREE GIT_INDEX_FILE GIT_PREFIX GIT_OBJECT_DIRECTORY GIT_ALTERNATE_OBJECT_DIRECTORIES GIT_COMMON_DIR
unset GIT_SSH_COMMAND GIT_SSH
export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null
export GIT_TERMINAL_PROMPT=0

REPO=$(cd "$(dirname "$0")/../.." && pwd)
FAKE_SSH="$REPO/tests/hooks/fixtures/fake-ssh.sh"
LEGACY_HOOK="$REPO/tests/hooks/fixtures/legacy-pre-push"
TMP=$(mktemp -d) || exit 2
PASS=0
FAILED=0
trap 'rm -rf "$TMP"' EXIT

ok() { PASS=$((PASS + 1)); echo "ok - $1"; }
bad() { FAILED=$((FAILED + 1)); echo "not ok - $1" >&2; }
check_eq() { if [ "$2" = "$3" ]; then ok "$1"; else bad "$1 (expected '$3', got '$2')"; fi; }
check_ne() { if [ "$2" != "$3" ]; then ok "$1"; else bad "$1 (got '$2', which must differ)"; fi; }
out_has() { if grep -q -- "$2" "$FX/out"; then ok "$1"; else bad "$1 (output lacks '$2'; output: $(tr '\n' '|' < "$FX/out" | cut -c1-400))"; fi; }

# new_fixture: FX (directory), W (work tree), R (bare remote), C0 (first commit), C (HEAD).
# Behaviour of the stub gates is set by files in $FX/behavior, outside the work tree, so they never dirty it.
new_fixture() {
  FX=$(mktemp -d "$TMP/fx.XXXXXX")
  R=$FX/remote.git
  W=$FX/work
  mkdir "$FX/behavior"
  git init -q --bare "$R"
  git init -q -b main "$W"
  (
    cd "$W" || exit 1
    git config user.email test@example.invalid
    git config user.name "Hook Test"
    git config core.autocrlf false
    git config commit.gpgsign false
    git config core.hooksPath .githooks
    mkdir -p .githooks scripts/lib
    cp "$REPO/.githooks/pre-push" .githooks/pre-push
    cp "$REPO/scripts/push-checked.sh" scripts/push-checked.sh
    cp "$REPO/scripts/lib/quality-evidence.sh" scripts/lib/quality-evidence.sh
    for gate in local images; do
      {
        echo '#!/bin/sh'
        echo "echo $gate >> \"$FX/log\""
        echo "[ ! -f \"$FX/behavior/$gate.sh\" ] || . \"$FX/behavior/$gate.sh\""
        echo "exit 0"
      } > "scripts/check-$gate.sh"
    done
    chmod +x .githooks/pre-push
    echo one > a && git add -A && git commit -q -m one
    echo two > a && git add -A && git commit -q -m two
    git remote add origin "$R"
  ) || { echo "fixture setup failed" >&2; exit 2; }
  : > "$FX/log"
  C0=$(git -C "$W" rev-parse HEAD~1)
  C=$(git -C "$W" rev-parse HEAD)
  T=$(git -C "$W" rev-parse 'HEAD^{tree}')
}
behave() { printf '%s\n' "$2" > "$FX/behavior/$1.sh"; }
remote_main() { git --git-dir="$R" rev-parse --verify -q refs/heads/main || echo none; }
runs_of() { grep -c "^$1\$" "$FX/log" || :; }
evidence_file() { echo "$W/.git/ebenyra-quality/evidence/$1"; }
has_evidence() { if [ -f "$(evidence_file "$1")" ]; then echo yes; else echo no; fi; }
lock_present() { if [ -d "$W/.git/ebenyra-quality/lock" ]; then echo yes; else echo no; fi; }
# pc [args]: runs push-checked in the fixture, output in $FX/out, exit code in PC_RC.
pc() { (cd "$W" && sh scripts/push-checked.sh "$@") > "$FX/out" 2>&1; PC_RC=$?; }
# lib "<shell code>": runs code with the evidence library loaded, inside the fixture.
lib() { (cd "$W" && . ./scripts/lib/quality-evidence.sh && eval "$1"); }
gpush() { (cd "$W" && git push "$@") > "$FX/out" 2>&1; GP_RC=$?; }
ssh_remote() { git -C "$W" remote set-url origin "ssh://fake$R"; }

echo "== success and failure of the gates =="
new_fixture
pc origin
check_eq "success: exit 0" "$PC_RC" 0
check_eq "success: remote has the validated commit" "$(remote_main)" "$C"
check_eq "success: evidence recorded" "$(has_evidence "$C")" yes
check_eq "success: each gate ran once" "$(runs_of local)/$(runs_of images)" "1/1"
check_eq "success: lock released" "$(lock_present)" no

new_fixture
behave local 'exit 3'
pc origin
check_eq "local gate failure: exit code passed through" "$PC_RC" 3
check_eq "local gate failure: image gate not run" "$(runs_of images)" 0
check_eq "local gate failure: nothing published" "$(remote_main)" none
check_eq "local gate failure: no evidence" "$(has_evidence "$C")" no
out_has "local gate failure: reported" "Local Quality Gate FAILED with exit 3"

new_fixture
behave images 'exit 5'
pc origin
check_eq "image gate failure: exit code passed through" "$PC_RC" 5
check_eq "image gate failure: nothing published" "$(remote_main)" none
check_eq "image gate failure: no evidence" "$(has_evidence "$C")" no

new_fixture
behave images 'echo "ok - scanned"; echo "scanner: HIGH finding" >&2; exit 1'
pc origin
check_eq "scanner failure after earlier ok lines: refused" "$PC_RC" 1
check_eq "scanner failure: nothing published" "$(remote_main)" none

new_fixture
behave images 'echo "Image gate passed."; exit 141'
pc origin
check_eq "gate that ends with 141 is not turned into success" "$PC_RC" 141
check_eq "gate 141: nothing published" "$(remote_main)" none
check_eq "gate 141: no evidence" "$(has_evidence "$C")" no
out_has "gate 141: named SIGPIPE" "SIGPIPE"

new_fixture
behave local "trap 'false' EXIT; exit 3"
pc origin
check_eq "a failing cleanup trap inside the gate keeps the gate failure" "$PC_RC" 3

new_fixture
behave local "touch \"$W/.git/ebenyra-quality/lock/extra\"; exit 3"
pc origin
check_eq "a failing cleanup of push-checked keeps the original failure" "$PC_RC" 3
out_has "failing cleanup is reported" "could not remove the lock"

echo "== interruption and closed output =="
new_fixture
behave local "echo \$\$ > \"$FX/gatepid\"; touch \"$FX/started\"; exec sleep 30"
(cd "$W" && exec sh scripts/push-checked.sh origin) > "$FX/out" 2>&1 &
pcpid=$!
n=0
while [ ! -f "$FX/started" ] && [ "$n" -lt 40 ]; do sleep 1; n=$((n + 1)); done
kill -TERM "$pcpid" 2>/dev/null
wait "$pcpid"
check_eq "interrupted: exit 143" "$?" 143
check_eq "interrupted: lock released" "$(lock_present)" no
check_eq "interrupted: no evidence" "$(has_evidence "$C")" no
check_eq "interrupted: nothing published" "$(remote_main)" none
if kill -0 "$(cat "$FX/gatepid" 2>/dev/null || echo 0)" 2>/dev/null; then bad "interrupted: the gate is still running"; else ok "interrupted: the running gate was stopped"; fi

new_fixture
behave local 'i=0; while [ $i -lt 3000 ]; do echo "gate line $i"; i=$((i + 1)); done'
( (cd "$W" && sh scripts/push-checked.sh origin 2>&1; echo $? > "$FX/rc") | head -n 3 > /dev/null )
check_ne "closed output stream: not reported as success" "$(cat "$FX/rc")" 0
check_eq "closed output stream: the gate had started before the stream closed" "$(runs_of local)" 1
check_eq "closed output stream: no evidence" "$(has_evidence "$C")" no
check_eq "closed output stream: nothing published" "$(remote_main)" none
check_eq "closed output stream: lock released" "$(lock_present)" no

echo "== long validation and remote disconnection =="
if ! command -v timeout > /dev/null 2>&1; then
  bad "timeout(1) is required for the idle timeout cases"
else
  new_fixture
  behave local 'sleep 7'
  ssh_remote
  git -C "$W" config core.hooksPath "$FX/legacyhooks"
  mkdir "$FX/legacyhooks" && cp "$LEGACY_HOOK" "$FX/legacyhooks/pre-push" && chmod +x "$FX/legacyhooks/pre-push"
  (cd "$W" && GIT_SSH_COMMAND="sh '$FAKE_SSH'" FAKE_IDLE=4 git push origin main) > "$FX/out" 2>&1
  check_eq "previous hook: a gate longer than the idle timeout ends in exit 141" "$?" 141
  check_eq "previous hook: nothing published although the gate passed" "$(remote_main)" none

  new_fixture
  behave local 'sleep 7'
  ssh_remote
  (cd "$W" && GIT_SSH_COMMAND="sh '$FAKE_SSH'" FAKE_IDLE=4 sh scripts/push-checked.sh origin) > "$FX/out" 2>&1
  check_eq "checked push: the same long gate and idle timeout publish" "$?" 0
  check_eq "checked push: remote has the commit" "$(remote_main)" "$C"
fi

new_fixture
ssh_remote
(cd "$W" && GIT_SSH_COMMAND="sh '$FAKE_SSH'" FAKE_MODE=die sh scripts/push-checked.sh origin) > "$FX/out" 2>&1
PC_RC=$?
check_ne "disconnection during publication: failure reported" "$PC_RC" 0
check_eq "disconnection: evidence kept for the retry" "$(has_evidence "$C")" yes
check_eq "disconnection: nothing published" "$(remote_main)" none
out_has "disconnection: retry advice" "run the same command again"
git -C "$W" remote set-url origin "$R"
pc origin
check_eq "retry after disconnection: published" "$PC_RC" 0
check_eq "retry after disconnection: gates were not run again" "$(runs_of local)/$(runs_of images)" "1/1"
check_eq "retry after disconnection: remote has the commit" "$(remote_main)" "$C"

echo "== the hook verifies evidence =="
new_fixture
gpush origin main
check_ne "plain git push without evidence is refused" "$GP_RC" 0
check_eq "no evidence: nothing published" "$(remote_main)" none
out_has "no evidence: points to push-checked" "scripts/push-checked.sh"

new_fixture
lib "qe_write $C $T 0 0"
gpush origin main
check_eq "valid evidence: plain git push is accepted" "$GP_RC" 0
check_eq "valid evidence: remote has the commit" "$(remote_main)" "$C"
check_eq "valid evidence: the hook ran no gate" "$(runs_of local)/$(runs_of images)" "0/0"

# refused <label> <phrase> : the push must fail, publish nothing and give the reason.
refused() {
  gpush origin main
  check_ne "$1: refused" "$GP_RC" 0
  check_eq "$1: nothing published" "$(remote_main)" none
  out_has "$1: reason" "$2"
}
now=$(date +%s)
new_fixture; lib "qe_write_custom 2 1 $C $T check-local.sh,check-images.sh 0 0 passed $now"; refused "wrong schema" "evidence schema"
new_fixture; lib "qe_write_custom 1 99 $C $T check-local.sh,check-images.sh 0 0 passed $now"; refused "wrong gate policy" "policy"
new_fixture; lib "qe_write_custom 1 1 $C $T check-local.sh 0 0 passed $now"; refused "fewer gates" "other gates"
new_fixture; lib "qe_write_custom 1 1 $C 1111111111111111111111111111111111111111 check-local.sh,check-images.sh 0 0 passed $now"; refused "other tree" "evidence belongs to tree"
new_fixture; lib "qe_write_custom 1 1 $C $T check-local.sh,check-images.sh 0 0 failed $now"; refused "failed result" "not passed"
new_fixture; lib "qe_write_custom 1 1 $C $T check-local.sh,check-images.sh 1 0 passed $now"; refused "local gate exit 1" "Local Quality Gate exit code"
new_fixture; lib "qe_write_custom 1 1 $C $T check-local.sh,check-images.sh 0 141 passed $now"; refused "image gate exit 141" "Image Gate exit code"
new_fixture; lib "qe_write_custom 1 1 $C $T check-local.sh,check-images.sh 0 0 passed $((now - 90000))"; refused "expired" "older than"
new_fixture; lib "qe_write_custom 1 1 $C $T check-local.sh,check-images.sh 0 0 passed $((now + 90000))"; refused "dated in the future" "future"
new_fixture
lib "qe_write $C0 $(git -C "$W" rev-parse 'HEAD~1^{tree}') 0 0"
refused "evidence only for an earlier commit" "no validation evidence"
new_fixture
lib "qe_write $C0 $(git -C "$W" rev-parse 'HEAD~1^{tree}') 0 0"
cp "$(evidence_file "$C0")" "$(evidence_file "$C")"
refused "evidence of another commit under this commit's name" "belongs to commit"
new_fixture
lib "qe_write $C $T 0 0"
sed 's/^local_rc=0/local_rc=1/' "$(evidence_file "$C")" > "$FX/e" && cp "$FX/e" "$(evidence_file "$C")"
refused "edited evidence" "corrupted"
new_fixture
lib "qe_write $C $T 0 0"
head -n 5 "$(evidence_file "$C")" > "$FX/e" && cp "$FX/e" "$(evidence_file "$C")"
refused "truncated evidence" "truncated"
new_fixture
lib "qe_write $C $T 0 0"
: > "$(evidence_file "$C")"
refused "empty evidence" "truncated"
new_fixture
lib "qe_write $C $T 0 0"
printf 'garbage\n' > "$(evidence_file "$C")"
refused "garbage evidence" "truncated"
new_fixture
lib "qe_write $C $T 0 0"
echo "late" > "$W/untracked"
refused "dirty worktree with valid evidence" "clean worktree"

new_fixture
lib "qe_write $C $T 0 0"
git -C "$W" branch other "$C0"
gpush origin other
check_ne "ref that is not the checked-out HEAD is refused" "$GP_RC" 0
out_has "other ref: reason" "Only checked-out HEAD"
check_eq "other ref: nothing published" "$(git --git-dir="$R" for-each-ref | wc -l | tr -d ' ')" 0
gpush origin main
check_eq "then the validated branch is accepted" "$GP_RC" 0
gpush origin :main
check_ne "deleting a remote branch is refused" "$GP_RC" 0
out_has "deletion: reason" "Only checked-out HEAD"
check_eq "deletion: the remote branch survives" "$(remote_main)" "$C"
git -C "$W" tag -a v1 -m annotated "$C0"
gpush origin v1
check_ne "an annotated tag is refused" "$GP_RC" 0
out_has "annotated tag: reason" "Only branches"
check_eq "tag: nothing published" "$(git --git-dir="$R" tag | wc -l | tr -d ' ')" 0
git -C "$W" tag lightweight "$C"
gpush origin lightweight
check_ne "a lightweight tag at HEAD is refused (only branches are published)" "$GP_RC" 0
out_has "lightweight tag: reason" "Only branches"
gpush origin "$C:refs/tags/by-hand"
check_ne "HEAD pushed to a tag ref is refused" "$GP_RC" 0
check_eq "tag refs: nothing published" "$(git --git-dir="$R" tag | wc -l | tr -d ' ')" 0

echo "== the state changes during validation =="
new_fixture
behave local "git -C \"$W\" commit -q --allow-empty -m moved"
pc origin
check_eq "HEAD moved during the gates: refused" "$PC_RC" 4
check_eq "HEAD moved: nothing published" "$(remote_main)" none
check_eq "HEAD moved: no evidence for either commit" "$(has_evidence "$C")/$(has_evidence "$(git -C "$W" rev-parse HEAD)")" "no/no"

new_fixture
behave images "echo changed >> \"$W/a\""
pc origin
check_eq "tracked file changed during the gates: refused" "$PC_RC" 4
check_eq "tracked change: nothing published" "$(remote_main)" none

new_fixture
behave images "echo new > \"$W/untracked\""
pc origin
check_eq "untracked file created during the gates: refused" "$PC_RC" 4

new_fixture
echo dirty > "$W/untracked"
pc origin
check_eq "dirty worktree before the run: refused" "$PC_RC" 2
check_eq "dirty worktree: no gate ran" "$(runs_of local)" 0

new_fixture
git -C "$W" checkout -q --detach
pc origin
check_eq "detached HEAD: refused" "$PC_RC" 2

new_fixture
pc origin develop
check_eq "branch argument other than the checked-out branch: refused" "$PC_RC" 2

echo "== repeated and concurrent runs =="
new_fixture
pc origin
pc origin
check_eq "repeated run: succeeds" "$PC_RC" 0
check_eq "repeated run: the gates ran once" "$(runs_of local)/$(runs_of images)" "1/1"
out_has "repeated run: reuse reported" "not run again"
echo three > "$W/a" && git -C "$W" add -A && git -C "$W" commit -q -m three
pc origin
check_eq "evidence is not reused for a new commit" "$(runs_of local)/$(runs_of images)" "2/2"

new_fixture
behave local "touch \"$FX/started\"; sleep 4"
(cd "$W" && sh scripts/push-checked.sh origin) > "$FX/out1" 2>&1 &
first=$!
n=0
while [ ! -f "$FX/started" ] && [ "$n" -lt 40 ]; do sleep 1; n=$((n + 1)); done
pc origin
check_eq "concurrent run: refused by the lock" "$PC_RC" 3
out_has "concurrent run: reason" "another checked publication"
wait "$first"
check_eq "concurrent run: the first run still succeeds" "$?" 0
check_eq "concurrent run: the gates ran once" "$(runs_of local)" 1

new_fixture
dead=$(sh -c 'echo $$')
mkdir -p "$W/.git/ebenyra-quality/lock" && echo "$dead" > "$W/.git/ebenyra-quality/lock/pid"
pc origin
check_eq "stale lock of a dead process is reclaimed" "$PC_RC" 0
out_has "stale lock: reported" "stale lock"

new_fixture
mkdir -p "$W/.git/ebenyra-quality/lock"
pc origin
check_eq "lock directory without a pid (crashed before writing it) is reclaimed" "$PC_RC" 0

new_fixture
git -C "$W" config status.showUntrackedFiles no
echo hidden > "$W/untracked"
pc origin
check_eq "untracked files are refused even with status.showUntrackedFiles=no" "$PC_RC" 2
lib "qe_write $C $T 0 0"
gpush origin main
check_ne "hook: untracked files are refused even with status.showUntrackedFiles=no" "$GP_RC" 0

new_fixture
pc --force
check_eq "a remote name that starts with '-' is refused" "$PC_RC" 2
check_eq "refused remote: no gate ran" "$(runs_of local)" 0

# Creation time: a zero-padded or over-long number must not slip past the future check.
new_fixture; lib "qe_write_custom 1 1 $C $T check-local.sh,check-images.sh 0 0 passed 0001"; refused "zero-padded creation time" "creation time"
new_fixture; lib "qe_write_custom 1 1 $C $T check-local.sh,check-images.sh 0 0 passed 99999999999999999999"; refused "over-long creation time" "creation time"


echo "== state hidden from git status, Compose inputs, evidence bytes =="
new_fixture
git -C "$W" update-index --assume-unchanged a
pc origin
check_eq "assume-unchanged file: push-checked refuses" "$PC_RC" 2
out_has "assume-unchanged file: reason" "hidden from git status"
check_eq "assume-unchanged file: no gate ran" "$(runs_of local)" 0
lib "qe_write $C $T 0 0"
gpush origin main
check_ne "assume-unchanged file: the hook refuses" "$GP_RC" 0
out_has "assume-unchanged file: hook reason" "hidden from git status"
check_eq "assume-unchanged file: nothing published" "$(remote_main)" none

new_fixture
git -C "$W" update-index --skip-worktree a
pc origin
check_eq "skip-worktree file: push-checked refuses" "$PC_RC" 2

new_fixture
(cd "$W" && COMPOSE_FILE=other.yaml sh scripts/push-checked.sh origin) > "$FX/out" 2>&1
check_eq "COMPOSE_FILE in the environment: refused" "$?" 2
out_has "COMPOSE_FILE: reason" "COMPOSE_FILE is set"
check_eq "COMPOSE_FILE: no gate ran" "$(runs_of local)" 0

new_fixture
printf 'compose.override.yaml\n.env\n' >> "$W/.git/info/exclude"
echo "services: {}" > "$W/compose.override.yaml"
pc origin
check_eq "an excluded compose.override.yaml is refused" "$PC_RC" 2
out_has "override file: reason" "compose.override.yaml"
rm -f "$W/compose.override.yaml"
echo "COMPOSE_PROFILES=none" > "$W/.env"
pc origin
check_eq "a COMPOSE_ variable in an ignored .env is refused" "$PC_RC" 2
out_has ".env: reason" ".env sets a COMPOSE_"
echo "UNRELATED=1" > "$W/.env"
pc origin
check_eq "an ignored .env without COMPOSE_ variables is accepted" "$PC_RC" 0

new_fixture
lib "qe_write $C $T 0 0"
printf 'extra bytes' >> "$(evidence_file "$C")"
refused "evidence with bytes after the checksum" "corrupted"

new_fixture
lib "qe_write $C $T 0 0"
git -C "$W" branch other "$C0"
gpush origin main other
check_ne "pushing HEAD together with another ref is refused as a whole" "$GP_RC" 0
out_has "multi-ref push: reason" "Only checked-out HEAD"
check_eq "multi-ref push: nothing published" "$(git --git-dir="$R" for-each-ref | wc -l | tr -d ' ')" 0

# The real gates start long-running children (docker compose run). Interruption stops the gate's shell and
# push-checked, not necessarily those children: that is the documented behaviour, asserted here without exec.
new_fixture
behave local "sleep 30 & echo \$! > \"$FX/grandchild\"; touch \"$FX/started\"; wait"
(cd "$W" && exec sh scripts/push-checked.sh origin) > "$FX/out" 2>&1 &
pcpid=$!
n=0
while [ ! -f "$FX/started" ] && [ "$n" -lt 40 ]; do sleep 1; n=$((n + 1)); done
kill -TERM "$pcpid" 2>/dev/null
wait "$pcpid"
check_eq "interrupted with a grandchild running: exit 143" "$?" 143
check_eq "interrupted with a grandchild: lock released" "$(lock_present)" no
check_eq "interrupted with a grandchild: no evidence" "$(has_evidence "$C")" no
check_eq "interrupted with a grandchild: nothing published" "$(remote_main)" none
kill "$(cat "$FX/grandchild" 2>/dev/null || echo 0)" 2>/dev/null

echo
echo "passed: $PASS, failed: $FAILED"
[ "$FAILED" = 0 ]
