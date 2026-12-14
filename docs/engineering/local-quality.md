# Local quality and self-hosted delivery

Owner decision, 2026-11-28: GitHub is source control and PR review only. No GitHub Actions, including self-hosted Actions runners, and no hosted CI/CD. Defer pipeline, runner and registry selection until EBENYRA infrastructure is chosen. Future controller and executors must run on EBENYRA-controlled infrastructure.

Install once per clone: `sh scripts/install-hooks.sh`. Git hooks run the Local Quality Gate before commit and merge commit, and push-checked refuses to publish when the pre-push hook is not installed. Publish with `sh scripts/push-checked.sh` (PowerShell: `pwsh scripts/push-checked.ps1`): it runs both gates to completion, records evidence for the exact commit and then pushes; the pre-push hook only verifies that evidence, requires a clean worktree and only allows the checked-out HEAD. Remote UI/API can bypass hooks, so check SHA/evidence before PR/merge. Never use --no-verify; a plain `git push` without evidence is refused on purpose ([details](#checked-publication-and-the-exit-141-incident)).

Git has no native pre-pull hook. Use `sh scripts/pull-checked.sh`: clean tree, pre-check, fast-forward-only pull, post-check. Failed post-check does not roll back fetched commits. Docker absence or failed tests block the operation.

`scripts/check-local.sh` (pre-commit, merge commit, checked pull and push) runs, in this order: the GitHub Actions prohibition check, Compose config, containerized Markdown lint, gitleaks secret scan, Hadolint, a syntax check (`sh -n`) of every shell script and hook (and that each hook is committed as mode 100755, because Git ignores a non-executable hook on Linux and macOS), the hook regression suite (`tests/hooks/run.sh`), the stub-based test of the optional graph helper (`tests/graphify/run.sh`), the removal of leftover containers of an earlier gate, a Docker memory check, and the Compose `test` service against two fresh PostgreSQL clusters, one for the financial services and one for the recovery control plane. `test` runs format check (Spotless), Checkstyle (which bans `float` and `double`), compiler warnings as errors, unit and seeded property tests, SpotBugs, and integration, concurrency, fault-injection, restart and database-guarantee tests, and the
[ArchUnit architecture gate](architecture-testing.md) with its controlled violations. No dummy passing service.

`scripts/check-images.sh` (run by push-checked before a push, unless valid evidence exists) builds every image, boots the synthetic sandbox, runs black-box smoke checks (including that neither database cluster is reachable from the services of the other), runs a per-database dump and restore drill (`scripts/restore-drill.sh`), scans images with Trivy (fails on fixable HIGH or CRITICAL findings and on secrets) and writes SBOMs to `.artifacts/sbom/`. `scripts/format.sh` applies the formatter.

Not yet automated: published-contract (OpenAPI) compatibility checks, SQL lint, and Maven dependency signature verification. Future self-hosted pipeline reuses these commands; no Actions or real-money approval.

The disaster-recovery drill is `sh scripts/dr/dr-drill.sh <compose project>` against an open sandbox; `scripts/check-images.sh` runs it before the restore drill. It backs up the four databases in the fixed order, registers the set with the real control plane, verifies it by restoring and recomputing with the other credential, checks the refusals by code, and restores one database ([runbook](../operations/disaster-recovery.md)). It runs no recovery and holds no key.

## Checked publication and the exit 141 incident

**Incident (reported 2026-12-12).** While publishing `docs/modular-architecture-standard` the pre-push hook ran both gates for about 15 to 20 minutes, printed `Image gate passed.`, and `git push` exited 141 without publishing anything. The same symptom had been seen with PR #5 (2026-12-08). The owner allowed one `git push --no-verify` for the tested documentation; that is not a standard practice.

**Root cause (reproduced; the server side is not measured).** Git opens the SSH session to `git-receive-pack` and reads the remote's ref advertisement *before* it runs pre-push, because the hook is given the remote object ids. The session is idle while the hook runs. A transport that drops an idle session closes it, and the first write of the pack then fails with `EPIPE`, which Git turns into `SIGPIPE` and exit 141 (`check_pipe` in Git's `write-or-die.c`), whatever the hook returned. `tests/hooks/run.sh` reproduces it with a test double for ssh that ends the session 4 s after it opens (a session-lifetime double, not a model of a real idle detector) and a 7 s hook: the previous hook prints success, the push exits 141, and the remote has no ref. The same test shows the repaired flow publishing under identical timings. What is **not** established: which party closed the session in the real incident (GitHub, a network device or the local network stack) and after how long. The earlier workaround, `ServerAliveInterval` in `GIT_SSH_COMMAND`, only moves the limit and depends on one machine's configuration; it is not used.

Other suspects were checked and ruled out as the cause: the gates do not pipe output through `head` or `tee`; `grep -q` after a pipe cannot change the status of a command that only ends on its own; the `EXIT` traps do not call `exit`; Git sends hook output to stderr; the hook reads all of its standard input.

**Repair.** The expensive gates no longer run inside Git's push.

```text
sh scripts/push-checked.sh [<remote> [<branch>]]
  hooks installed (else refuse) -> named branch -> lock (one run per clone) -> clean worktree, nothing hidden from git status
  -> evidence for HEAD valid? reuse
  else: check-local.sh, then check-images.sh (children; exit codes kept and named)
  -> HEAD, tree and worktree unchanged? -> write evidence atomically -> git push <remote> <commit>:refs/heads/<branch>
pre-push (seconds): clean worktree, nothing hidden, only HEAD to refs/heads/*, evidence for this commit and tree verified, else refuse
```

Evidence lives in `<git common dir>/ebenyra-quality/evidence/<commit>`, outside tracked content. It records schema, gate policy version, commit, tree (which covers the tracked gate scripts, hooks and Compose files), the gates that ran, both exit codes, the result and the time, and ends with a SHA-256 of those lines. That checksum is unkeyed: it detects accidental damage, not forgery. The hook refuses missing, malformed, truncated, corrupted, other-commit, other-tree, other-policy, failed and expired (older than 24 hours; scans and pinned images age) evidence and evidence dated in the future. `QE_POLICY` in `scripts/lib/quality-evidence.sh` is defensive data only: any change of the gate set is a new commit and already needs new evidence. A failed or interrupted run leaves no evidence. If `git push` itself fails (network), the evidence stays and the same command pushes without running the gates again.

**Exit codes.** push-checked returns the exit code of the failing gate, or of `git push`, unchanged, and names the usual ones (141 SIGPIPE, 130 SIGINT, 137 SIGKILL, 143 SIGTERM). A gate that ends with 141 is a failure, never a success. Its own cleanup cannot replace the first failure. Output goes straight to the terminal: if the terminal or a pipe closes, the run fails and no evidence is written.

**Fail closed.** Every inspection of the repository state reads the exit code of the git command separately from its output (`qe_worktree_clean`, `qe_hidden_changes` in `scripts/lib/quality-evidence.sh`): a `git status` or `git ls-files` that fails with empty output (a corrupted index, for example) is a refusal and never reads as "clean" or "nothing hidden". This applies to pre-push, push-checked (before validation, after validation and when evidence is reused), `pull-checked.sh`, `pre-commit`, and to the file listings of `check-local.sh` and `check-dockerfiles.sh`, which would otherwise skip their checks on an empty list. push-checked also requires the pre-push hook to be installed and usable (`core.hooksPath` is `.githooks`, `.githooks/pre-push` exists and is committed as mode 100755); otherwise it refuses with a pointer to `sh scripts/install-hooks.sh`. It never installs a hook, changes configuration or falls back to `--no-verify`.

**Unchanged by design.** `pre-commit` and `pre-merge-commit` hold no connection; `pull-checked.sh` runs its checks before and after a short `git pull --ff-only`, not inside a transport.

**Commands.**

| Task | Command |
|---|---|
| Install hooks, once per clone | `sh scripts/install-hooks.sh` |
| Commit | `git commit` (pre-commit runs the Local Quality Gate; it refuses unstaged and untracked changes) |
| Publish the current branch | `sh scripts/push-checked.sh` or `pwsh scripts/push-checked.ps1` |
| Pull | `sh scripts/pull-checked.sh` or `pwsh scripts/pull-checked.ps1` |
| Hook regression suite | `sh tests/hooks/run.sh` (Windows Git Bash or Linux); `sh tests/hooks/run-linux.sh` (pinned Linux container) |

**Troubleshooting.**

- `Push refused: no validation evidence ...`: run `sh scripts/push-checked.sh`. The hook never runs the gates itself.
- `evidence ... older than 24 hours` or `belongs to commit/tree`: the commit changed or the evidence aged; run push-checked again.
- `another checked publication (pid N) is running`: wait for it. A lock whose process is gone is reclaimed automatically (an empty lock after 3 s); if every run is refused and no push-checked is running, remove `.git/ebenyra-quality/lock` by hand (for example after a pid was reused by an unrelated process).
- `git push exited 128` or 141 after both gates passed: the transport failed; run the same command again, the gates are not repeated.
- `git status failed` or `git ls-files failed`: the repository state cannot be read (corrupted index, damaged repository); repair it. Nothing is treated as clean.
- `core.hooksPath is ... not .githooks` or `.githooks/pre-push is ...`: run `sh scripts/install-hooks.sh`; if the hook file itself is missing or not committed with mode 100755, restore it first.
- `a file is hidden from git status`: a file is flagged assume-unchanged or skip-worktree (or the clone is sparse), so the gates would validate content that differs from the commit; clear the flag (`git update-index --no-assume-unchanged --no-skip-worktree <file>`).
- `COMPOSE_... is set` or `compose.override.yaml ...`: an environment variable, an override file or an ignored `.env` would change which services Compose runs for the gates; remove it for the run.
- A run interrupted with Ctrl+C: see "Interrupted runs" below.
- Evidence is never tracked; delete `.git/ebenyra-quality/` to discard all of it.

**Limits.**

- The evidence is a developer-workflow safeguard, not an independent attestation. Anyone who can write to the clone can forge it or use `--no-verify`, as before, and a remote UI or API can publish without hooks. Server-side branch protection is the control over what reaches `main`.
- What it proves: the two gate scripts exited 0 for this commit, while the tracked worktree matched the commit at the start and at the end of the run. What it does not prove: that the gates read exactly the committed bytes (see "The live worktree"), which image digests or scanner database were used (no digests, SBOM hashes or scanner date are recorded), or anything about the Docker host. Pasted evidence lines are self-reported text: only the commit SHA can be checked against the PR head.
- Evidence does not leave the clone. push-checked prints the evidence lines at the end of every run; put them in the PR description or the progress log.
- The hook publishes branches only (`refs/heads/*`, always the validated HEAD); tags and deletions are refused. It does not restrict which branch name receives HEAD, does not look at force pushes, the remote or push options, and does not know which remote was validated: evidence is per commit and valid for any remote for 24 hours.
- Untracked files count as dirty even with `status.showUntrackedFiles=no`. Files hidden from `git status` (assume-unchanged, skip-worktree, sparse checkout), `COMPOSE_*` variables, compose override files and a `.env` that sets `COMPOSE_*` are refused. Other ignored files are not: they are inside the repository directory that the gates mount.
- The lock covers one clone and its worktrees, and only runs of push-checked. A direct gate run, a pre-commit gate or a second clone on the same Docker host is not serialized, and Docker names are global (`ebenyra-smoke`, the `ebenyra/<service>:local` image tags, the `ebenyra-trivy-cache` volume): run one gate at a time. The lock is advisory (`mkdir`), trusts a pid (a process in another pid namespace, such as WSL next to Git Bash, looks dead), and a narrow reclaim race can let two runs start; the likely result is a failed run, not a false pass.
- A run interrupted during `check-images.sh` can leave `.artifacts/<service>.tar` and SBOMs from an earlier commit in `.artifacts/`; the evidence does not bind them.
- Windows evidence comes from Git for Windows (Git Bash, `sh.exe`) and PowerShell 7; Linux evidence comes from a container (BusyBox ash, Alpine), not a Linux host. The PowerShell wrappers are tested only manually.
- The original disconnection of 2026-12-12 has not been attributed to GitHub, a network device or the local stack; the repair removes the dependency on any idle timeout rather than measuring one.

**The live worktree.** The gates read the working directory (`.:/src:ro` in `compose.yaml`; the copy in `scripts/container-verify.sh` excludes only `.git`, `graphify-out` and `target`). push-checked refuses a dirty tree, hidden files and Compose overrides, and compares HEAD, tree and cleanliness again after the gates, so a file left modified is caught. Not caught: an edit made and reverted during the 20 minute run, and ignored files that the gates happen to read. Validating an exact-commit snapshot (a detached `git worktree add` of the commit, with the unchanged gates run from inside it) is practical, because every script starts with `cd "$(git rev-parse --show-toplevel)"` and all mounts are relative, but it changes what the gates validate and needs its own approval: the Compose project name, the `maven-repo` volume and the container cleanup label follow the directory name (a cold Maven cache on every run unless the project is pinned), SBOMs would have to be copied back to `.artifacts/sbom`, Windows paths under `%TEMP%` are longer, Docker Desktop must share the path, an interrupted run leaves a registered worktree to prune, and gitleaks and markdownlint would no longer see ignored local files. It also does not remove the Docker-global names above. It stays an accepted local-workflow limitation until the owner decides.

**Interrupted runs.** Ctrl+C or a terminated terminal stops push-checked, releases its lock, writes no evidence and returns 130, 143 or 129; it stops the gate's shell, not necessarily the processes that the gate started (`docker compose run`), so containers may keep running until the next gate run removes them. Recovery on the next run is kept on purpose: (1) `check-images.sh` removes only its own fixed project (`-p ebenyra-smoke`, `down --volumes --remove-orphans`), which is safe for unrelated workloads, and `check-local.sh` removes only containers that carry its Compose project and service labels; (2) a handler cannot help after SIGKILL or the out of memory killer, so next-run recovery is needed anyway; (3) cleaning up inside a handler needs the gates to run their long steps in the background (POSIX shells defer a trap until the foreground command returns), which is a change to the gates themselves; (4) no broad Docker command (`prune`, removal by image name) is acceptable. Known weakness: the `check-local.sh` filter is the Compose project name derived from the directory name, so another clone with the same directory name would also match; pinning the project name would fix it but renames the `maven-repo` volume (a cold first run), and is left as a follow-up for the owner.

## Memory profile of the gate

The gate runs in Docker and must not take memory that the host needs. The limits are in `compose.yaml` and were measured on
2026-12-09 on one machine with WSL limited to 10 GB (`memory=10GB`, `swap=4GB`, `autoMemoryReclaim=dropCache`), for the
full `docker compose run --rm test` with synthetic data. The numbers are an observation on that machine, not a capacity
commitment.

| Container | Limit | Observed peak |
|---|---|---|
| `test` (Maven, forked test JVMs, child services) | 5 GiB, no swap | 3.2 GiB |
| `test-db` (four financial databases, in memory) | 1 GiB, tmpfs 768 MiB | 317 MiB |
| `test-control-db` (control plane, in memory) | 1.5 GiB, tmpfs 1 GiB | 881 MiB |

- Every JVM of the gate has `-Xmx1280m`, a metaspace limit and `-XX:+ExitOnOutOfMemoryError` (`JAVA_TOOL_OPTIONS`), and the
  Maven launcher `-Xmx512m`. An out of memory error then ends the gate with a clear cause. Do not raise a limit to hide a
  leak: investigate first (`docker stats`).
- The control database is larger because the tests of the evidence limits store tens of megabytes of statements. A first
  attempt with 512 MiB crashed that database (`the database system is in recovery mode`), which is the reason for the size.
- `scripts/check-local.sh` refuses a Docker VM below 8 GiB and removes the containers of an earlier gate that was killed
  (the project label of this repository only), because a killed hook leaves its containers running and holding memory.
- Run one gate at a time. The host watched during the measurement kept at least 8.7 GB free.
