#!/bin/sh
# Validation evidence shared by scripts/push-checked.sh (writer) and .githooks/pre-push (verifier).
# Sourced, never executed. POSIX sh.
#
# The evidence says: "the Local Quality Gate and the Image Gate both exited 0 for this exact commit and tree
# under this gate policy, at this time". It is a developer-workflow safeguard, not an independent attestation:
# anyone with write access to the repository directory can forge it, exactly as they can use --no-verify.
#
# Location: <git common dir>/ebenyra-quality/evidence/<commit>. Inside .git, so it is never tracked, and shared
# by every worktree of the clone. The file has exactly ten lines, in this order, and the last one is the SHA-256
# of the first nine:
#   schema, policy, commit, tree, gates, local_rc, image_rc, result, created_epoch, sha256

QE_SCHEMA=1
# Bump when the set of gates, or what they must prove, changes: older evidence is then refused.
QE_POLICY=1
QE_GATES="check-local.sh,check-images.sh"
# Scans and pinned images age, so the evidence does too.
QE_MAX_AGE=86400
QE_MAX_SKEW=300
QE_REASON=""

qe_root() {
  _qe_common=$(git rev-parse --git-common-dir) || return 1
  _qe_abs=$(cd "$_qe_common" && pwd) || return 1
  printf '%s/ebenyra-quality' "$_qe_abs"
}

qe_sha256() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum | cut -d' ' -f1
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 | cut -d' ' -f1
  else
    echo "No sha256sum or shasum available." >&2
    return 1
  fi
}

# qe_body schema policy commit tree gates local_rc image_rc result created_epoch
qe_body() {
  printf 'schema=%s\npolicy=%s\ncommit=%s\ntree=%s\ngates=%s\nlocal_rc=%s\nimage_rc=%s\nresult=%s\ncreated_epoch=%s\n' \
    "$1" "$2" "$3" "$4" "$5" "$6" "$7" "$8" "$9"
}

qe_is_hex() {
  case "$1" in
    ""|*[!0-9a-f]*) return 1 ;;
  esac
  case "${#1}" in 40|64) return 0 ;; esac
  return 1
}

# Same arguments as qe_body. Writes atomically (temporary file in the same directory, then rename).
qe_write_custom() {
  qe_is_hex "$3" || { echo "Refusing to write evidence for '$3'." >&2; return 1; }
  _qe_r=$(qe_root) || return 1
  mkdir -p "$_qe_r/evidence" || return 1
  _qe_sum=$(qe_body "$@" | qe_sha256) || return 1
  [ -n "$_qe_sum" ] || return 1
  _qe_tmp="$_qe_r/evidence/.tmp.$$"
  { qe_body "$@"; printf 'sha256=%s\n' "$_qe_sum"; } > "$_qe_tmp" || { rm -f "$_qe_tmp"; return 1; }
  mv -f "$_qe_tmp" "$_qe_r/evidence/$3" || { rm -f "$_qe_tmp"; return 1; }
}

# qe_write commit tree local_rc image_rc  (a passed record; callers write only after both gates returned 0)
qe_write() {
  qe_write_custom "$QE_SCHEMA" "$QE_POLICY" "$1" "$2" "$QE_GATES" "$3" "$4" passed "$(date +%s)"
}

qe_remove() {
  qe_is_hex "$1" || return 0
  _qe_r=$(qe_root) || return 0
  rm -f "$_qe_r/evidence/$1"
}

# qe_verify commit tree. Returns 0 only for complete, intact, current evidence of this commit and tree.
# On refusal it returns 1 and leaves the cause in QE_REASON.
qe_verify() {
  QE_REASON=""
  _qe_commit=$1
  _qe_tree=$2
  qe_is_hex "$_qe_commit" || { QE_REASON="invalid commit id"; return 1; }
  _qe_r=$(qe_root) || { QE_REASON="no git directory"; return 1; }
  _qe_f="$_qe_r/evidence/$_qe_commit"
  if [ ! -f "$_qe_f" ] || [ ! -r "$_qe_f" ]; then
    QE_REASON="no validation evidence for commit $_qe_commit"
    return 1
  fi
  _qe_lines=$(wc -l < "$_qe_f" | tr -d ' ')
  if [ "$_qe_lines" != 10 ]; then
    QE_REASON="evidence is malformed or truncated ($_qe_lines lines, expected 10)"
    return 1
  fi
  _qe_n=0
  for _qe_key in schema policy commit tree gates local_rc image_rc result created_epoch sha256; do
    _qe_n=$((_qe_n + 1))
    _qe_line=$(sed -n "${_qe_n}p" "$_qe_f")
    case "$_qe_line" in
      "$_qe_key="*) ;;
      *) QE_REASON="evidence is malformed (line $_qe_n is not $_qe_key)"; return 1 ;;
    esac
    eval "_qe_v_$_qe_key=\${_qe_line#\"\$_qe_key=\"}"
  done
  _qe_actual=$(head -n 9 "$_qe_f" | qe_sha256) || { QE_REASON="no sha256 tool"; return 1; }
  [ -n "$_qe_actual" ] || { QE_REASON="no sha256 tool"; return 1; }
  # Byte-exact: the file is the nine lines and the checksum line, with nothing after it.
  if [ "$_qe_actual" != "$_qe_v_sha256" ] || [ "$(cat "$_qe_f")" != "$(head -n 9 "$_qe_f"; printf 'sha256=%s' "$_qe_actual")" ]; then
    QE_REASON="evidence is corrupted (checksum mismatch)"
    return 1
  fi
  [ "$_qe_v_schema" = "$QE_SCHEMA" ] || { QE_REASON="evidence schema $_qe_v_schema is not $QE_SCHEMA"; return 1; }
  [ "$_qe_v_policy" = "$QE_POLICY" ] || { QE_REASON="evidence gate policy $_qe_v_policy is not $QE_POLICY"; return 1; }
  [ "$_qe_v_gates" = "$QE_GATES" ] || { QE_REASON="evidence covers other gates ($_qe_v_gates)"; return 1; }
  [ "$_qe_v_commit" = "$_qe_commit" ] || { QE_REASON="evidence belongs to commit $_qe_v_commit"; return 1; }
  [ "$_qe_v_tree" = "$_qe_tree" ] || { QE_REASON="evidence belongs to tree $_qe_v_tree, not $_qe_tree"; return 1; }
  [ "$_qe_v_result" = passed ] || { QE_REASON="evidence result is '$_qe_v_result', not passed"; return 1; }
  [ "$_qe_v_local_rc" = 0 ] || { QE_REASON="Local Quality Gate exit code was $_qe_v_local_rc"; return 1; }
  [ "$_qe_v_image_rc" = 0 ] || { QE_REASON="Image Gate exit code was $_qe_v_image_rc"; return 1; }
  case "$_qe_v_created_epoch" in
    ""|0*|*[!0-9]*) QE_REASON="evidence has no valid creation time"; return 1 ;;
  esac
  if [ "${#_qe_v_created_epoch}" -gt 11 ]; then
    QE_REASON="evidence has no valid creation time"
    return 1
  fi
  _qe_now=$(date +%s)
  if [ "$_qe_v_created_epoch" -gt $((_qe_now + QE_MAX_SKEW)) ]; then
    QE_REASON="evidence is dated in the future"
    return 1
  fi
  if [ $((_qe_now - _qe_v_created_epoch)) -gt "$QE_MAX_AGE" ]; then
    QE_REASON="evidence is older than $((QE_MAX_AGE / 3600)) hours"
    return 1
  fi
  return 0
}

# Names the exit codes that a failed gate commonly reports, so that a log says what happened.
qe_rc_name() {
  case "$1" in
    129) echo "SIGHUP: terminal or session closed" ;;
    130) echo "SIGINT: interrupted" ;;
    137) echo "SIGKILL: killed, often by the out of memory killer" ;;
    141) echo "SIGPIPE: a pipe or output stream was closed while the gate wrote to it" ;;
    143) echo "SIGTERM: terminated" ;;
    126) echo "command found but not executable" ;;
    127) echo "command not found" ;;
    *) echo "gate failure" ;;
  esac
}

# qe_worktree_clean: 0 when git status succeeded and reports nothing (untracked files included); 1 when it reports
# changes; 2 when git status itself failed. The exit code is read separately from the output: an empty output of a
# failed command must never read as "clean". The cause is left in QE_REASON.
qe_worktree_clean() {
  QE_REASON=""
  _qe_status=$(git status --porcelain --untracked-files=all)
  _qe_rc=$?
  if [ "$_qe_rc" != 0 ]; then
    QE_REASON="git status failed (exit $_qe_rc), so the state of the worktree cannot be verified"
    return 2
  fi
  if [ -n "$_qe_status" ]; then
    QE_REASON="the worktree is not clean (commit or stash every change, including untracked files)"
    return 1
  fi
  return 0
}

# Files that git status does not report although they may differ from HEAD: assume-unchanged, skip-worktree and
# sparse checkout entries. A gate would then validate content that the evidence does not describe.
# Returns 0 when git ls-files succeeded and found none; 1 when it found one; 2 when git ls-files failed.
# The cause is left in QE_REASON.
qe_hidden_changes() {
  QE_REASON=""
  _qe_list=$(git ls-files -v)
  _qe_rc=$?
  if [ "$_qe_rc" != 0 ]; then
    QE_REASON="git ls-files failed (exit $_qe_rc), so files hidden from git status cannot be ruled out"
    return 2
  fi
  _qe_hidden=$(printf '%s\n' "$_qe_list" | grep -E '^[a-zS] ' | head -n 1 || :)
  if [ -n "$_qe_hidden" ]; then
    QE_REASON="a file is hidden from git status (assume-unchanged, skip-worktree or sparse checkout): ${_qe_hidden#? }"
    return 1
  fi
  return 0
}

# The hook that verifies the evidence must be installed and usable here, or a plain git push is not checked at all.
# Run from the repository root. Returns 1 with the cause in QE_REASON. Nothing is installed or changed.
qe_hooks_installed() {
  QE_REASON=""
  _qe_hp=$(git config --get core.hooksPath 2>/dev/null)
  _qe_rc=$?
  # 1 means "not set"; anything above 1 means that git could not read its configuration.
  if [ "$_qe_rc" -gt 1 ]; then
    QE_REASON="git config failed (exit $_qe_rc), so the hook installation cannot be verified"
    return 1
  fi
  if [ "$_qe_hp" != ".githooks" ]; then
    QE_REASON="core.hooksPath is '${_qe_hp:-unset}', not .githooks, so git push is not verified by pre-push; run: sh scripts/install-hooks.sh (if it reports another value, unset that value first: git config --local --unset core.hooksPath)"
    return 1
  fi
  if [ ! -f .githooks/pre-push ] || [ ! -r .githooks/pre-push ]; then
    QE_REASON=".githooks/pre-push is missing or unreadable; restore it, then run: sh scripts/install-hooks.sh"
    return 1
  fi
  _qe_idx=$(git ls-files -s -- .githooks/pre-push)
  _qe_rc=$?
  if [ "$_qe_rc" != 0 ]; then
    QE_REASON="git ls-files failed (exit $_qe_rc), so the mode of .githooks/pre-push cannot be verified"
    return 1
  fi
  case "$_qe_idx" in
    "100755 "*) ;;
    *) QE_REASON=".githooks/pre-push is not committed with mode 100755, which Git on Linux and macOS ignores; fix it, then run: sh scripts/install-hooks.sh"; return 1 ;;
  esac
  case "$(uname -s 2>/dev/null)" in
    MINGW*|MSYS*) ;;
    *) [ -x .githooks/pre-push ] || { QE_REASON=".githooks/pre-push is not executable; run: sh scripts/install-hooks.sh"; return 1; } ;;
  esac
  return 0
}

# Inputs outside the commit that make Compose run other services than the committed ones. Refused before the gates
# run: the evidence would name a tree whose gates were not the ones that ran. Run from the repository root.
# Returns 1 with the cause in QE_REASON.
qe_gate_environment() {
  QE_REASON=""
  for _qe_var in COMPOSE_FILE COMPOSE_PROFILES COMPOSE_PROJECT_NAME COMPOSE_PATH_SEPARATOR; do
    eval "_qe_val=\${$_qe_var:-}"
    if [ -n "$_qe_val" ]; then
      QE_REASON="$_qe_var is set in the environment and changes which services Compose runs; unset it"
      return 1
    fi
  done
  for _qe_f in compose.override.yaml compose.override.yml docker-compose.override.yaml docker-compose.override.yml; do
    if [ -e "$_qe_f" ]; then
      QE_REASON="$_qe_f is merged into the gate's Compose project automatically; move it away for the run"
      return 1
    fi
  done
  if [ -f .env ] && grep -Eq '^[[:space:]]*(export[[:space:]]+)?COMPOSE_(FILE|PROFILES|PROJECT_NAME|PATH_SEPARATOR)=' .env; then
    QE_REASON=".env sets a COMPOSE_* variable that changes which services Compose runs; remove it for the run"
    return 1
  fi
  return 0
}
