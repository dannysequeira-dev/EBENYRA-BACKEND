# Local quality and self-hosted delivery

Owner decision, 2026-11-28: GitHub is source control and PR review only. No GitHub Actions, including self-hosted Actions runners, and no hosted CI/CD. Defer pipeline, runner and registry selection until EBENYRA infrastructure is chosen. Future controller and executors must run on EBENYRA-controlled infrastructure.

Install once per clone: `sh scripts/install-hooks.sh`. Git hooks run the Local Quality Gate before commit and merge commit. Publish with `sh scripts/push-checked.sh` (PowerShell: `pwsh scripts/push-checked.ps1`): it runs both gates to completion, records evidence for the exact commit and then pushes; the pre-push hook only verifies that evidence, requires a clean worktree and only allows the checked-out HEAD. Remote UI/API can bypass hooks, so check SHA/evidence before PR/merge. Never use --no-verify; a plain `git push` without evidence is refused on purpose ([details](#checked-publication-and-the-exit-141-incident)).

Git has no native pre-pull hook. Use `sh scripts/pull-checked.sh`: clean tree, pre-check, fast-forward-only pull, post-check. Failed post-check does not roll back fetched commits. Docker absence or failed tests block the operation.

`scripts/check-local.sh` (pre-commit, merge commit, checked pull and push) runs: the GitHub Actions prohibition check, Compose config, the hook regression suite (`tests/hooks/run.sh`), a syntax check (`sh -n`) of every shell script, containerized Markdown lint, gitleaks secret scan, Hadolint, and the Compose `test` service against two fresh PostgreSQL clusters, one for the financial services and one for the recovery control plane. `test` runs format check (Spotless), Checkstyle (which bans `float` and `double`), compiler warnings as errors, unit and seeded property tests, SpotBugs, and integration, concurrency, fault-injection, restart and database-guarantee tests, and the
[ArchUnit architecture gate](architecture-testing.md) with its controlled violations. No dummy passing service.

`scripts/check-images.sh` (run by push-checked before a push, unless valid evidence exists) builds every image, boots the synthetic sandbox, runs black-box smoke checks (including that neither database cluster is reachable from the services of the other), runs a per-database dump and restore drill (`scripts/restore-drill.sh`), scans images with Trivy (fails on fixable HIGH or CRITICAL findings and on secrets) and writes SBOMs to `.artifacts/sbom/`. `scripts/format.sh` applies the formatter.

Not yet automated: published-contract (OpenAPI) compatibility checks, SQL lint, and Maven dependency signature verification. Future self-hosted pipeline reuses these commands; no Actions or real-money approval.

The disaster-recovery drill is `sh scripts/dr/dr-drill.sh <compose project>` against an open sandbox; `scripts/check-images.sh` runs it after the restore drill. It backs up the four databases in the fixed order, registers the set with the real control plane, verifies it by restoring and recomputing with the other credential, checks the refusals by code, and restores one database ([runbook](../operations/disaster-recovery.md)). It runs no recovery and holds no key.

## Checked publication and the exit 141 incident

**Incident (reported 2026-12-12).** While publishing `docs/modular-architecture-standard` the pre-push hook ran both gates for about 15 to 20 minutes, printed `Image gate passed.`, and `git push` exited 141 without publishing anything. The same symptom had been seen with PR #5 (2026-12-08). The owner allowed one `git push --no-verify` for the tested documentation; that is not a standard practice.

**Root cause (reproduced; the server side is not measured).** Git opens the SSH session to `git-receive-pack` and reads the remote's ref advertisement *before* it runs pre-push, because the hook is given the remote object ids. The session is idle while the hook runs. A transport that drops an idle session closes it, and the first write of the pack then fails with `EPIPE`, which Git turns into `SIGPIPE` and exit 141 (`check_pipe` in Git's `write-or-die.c`), whatever the hook returned. `tests/hooks/run.sh` reproduces it with a test double for ssh that drops the session 2 s after it opens and a 4 s hook: the previous hook prints success, the push exits 141, and the remote has no ref. The same test shows the repaired flow publishing under identical timings. What is **not** established: which party closed the session in the real incident (GitHub, a network device or the local network stack) and after how long. The earlier workaround, `ServerAliveInterval` in `GIT_SSH_COMMAND`, only moves the limit and depends on one machine's configuration; it is not used.

Other suspects were checked and ruled out as the cause: the gates do not pipe output through `head` or `tee`; `grep -q` after a pipe cannot change the status of a command that only ends on its own; the `EXIT` traps do not call `exit`; Git sends hook output to stderr; the hook reads all of its standard input.

**Repair.** The expensive gates no longer run inside Git's push.

```text
sh scripts/push-checked.sh [<remote> [<branch>]]
  lock (one run per clone) -> named branch, clean worktree -> evidence for HEAD valid? reuse
  else: check-local.sh, then check-images.sh (children; exit codes kept and named)
  -> HEAD, tree and worktree unchanged? -> write evidence atomically -> git push <remote> <commit>:refs/heads/<branch>
pre-push (seconds): clean worktree, only HEAD, evidence for this commit and tree verified, else refuse
```

Evidence lives in `<git common dir>/ebenyra-quality/evidence/<commit>`, outside tracked content. It records schema, gate policy version, commit, tree (which covers the tracked gate scripts, hooks and Compose files; ignored files such as `.env`, the Docker daemon state and the scanner database are not bound), the gates that ran, both exit codes, the result and the time, and is protected by a SHA-256 of those lines. The hook refuses missing, malformed, truncated, corrupted, other-commit, other-tree, other-policy, failed and expired (older than 24 hours; scans and pinned images age) evidence and evidence dated in the future. `QE_POLICY` in `scripts/lib/quality-evidence.sh` is a second marker for a change of the gate set; any such change is a new commit and already needs new evidence. A failed or interrupted run leaves no evidence. If `git push` itself fails (network), the evidence stays and the same command pushes without running the gates again.

**Exit codes.** push-checked returns the exit code of the failing gate, or of `git push`, unchanged, and names the usual ones (141 SIGPIPE, 130 SIGINT, 137 SIGKILL, 143 SIGTERM). A gate that ends with 141 is a failure, never a success. Its own cleanup cannot replace the first failure. Output goes straight to the terminal: if the terminal or a pipe closes, the run fails and no evidence is written.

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
- `another checked publication (pid N) is running`: wait for it. A lock whose process is gone is reclaimed automatically; remove `.git/ebenyra-quality/lock` only if a pid is reused by an unrelated process.
- `git push exited 128` or 141 after both gates passed: the transport failed; run the same command again, the gates are not repeated.
- An interruption stops the gate's shell, not necessarily the processes it started (`docker compose run`); the leftover containers remain until the next run, which removes them first (both gates do).
- Evidence is never tracked; delete `.git/ebenyra-quality/` to discard all of it.

**Limits.** The hook publishes branches only (`refs/heads/*`, always the validated HEAD); tags and deletions are refused. Untracked files count as dirty even with `status.showUntrackedFiles=no`. The gates validate the live worktree, and only its final state is compared with the commit: an edit made and reverted during a run is not detected. The evidence is a developer-workflow safeguard, not an independent attestation: anyone who can write to the clone can forge it or use `--no-verify`, as before, and a remote UI or API can publish without hooks. Evidence does not leave the clone: push-checked prints the evidence lines at the end of every run, and the PR description or the progress log must carry them (commit, tree, policy, exit codes, time), so that a reviewer can check the SHA and the recorded results. Windows evidence comes from Git for Windows (Git Bash, `sh.exe`) and PowerShell 7; Linux evidence comes from a container (BusyBox ash, Alpine), not a Linux host. The lock is advisory (`mkdir`) and trusts a pid; a reused pid could delay a run, not weaken a gate. The time between the final check of the tree and `git push` is covered by the hook, which verifies HEAD, tree and evidence again.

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
