# Local quality and self-hosted delivery

Owner decision, 2026-11-28: GitHub is source control and PR review only. No GitHub Actions, including self-hosted Actions runners, and no hosted CI/CD. Defer pipeline, runner and registry selection until EBENYRA infrastructure is chosen. Future controller and executors must run on EBENYRA-controlled infrastructure.

Install once per clone: `sh scripts/install-hooks.sh`. Git hooks run local Docker checks before commit, merge commit and push. Pre-push requires a clean worktree and only allows checked-out HEAD; remote UI/API can bypass hooks, so check SHA/evidence before PR/merge. Never use --no-verify.

Git has no native pre-pull hook. Use `sh scripts/pull-checked.sh`: clean tree, pre-check, fast-forward-only pull, post-check. Failed post-check does not roll back fetched commits. Docker absence or failed tests block the operation.

`scripts/check-local.sh` (pre-commit, merge commit and push) runs: Compose config, a syntax check (`sh -n`) of every shell script, containerized Markdown lint, gitleaks secret scan, Hadolint, and the Compose `test` service against two fresh PostgreSQL clusters, one for the financial services and one for the recovery control plane. `test` runs format check (Spotless), Checkstyle (which bans `float` and `double`), compiler warnings as errors, unit and seeded property tests, SpotBugs, and integration, concurrency, fault-injection, restart and database-guarantee tests, and the
[ArchUnit architecture gate](architecture-testing.md) with its controlled violations. No dummy passing service.

`scripts/check-images.sh` (pre-push) builds every image, boots the synthetic sandbox, runs black-box smoke checks (including that neither database cluster is reachable from the services of the other), runs a per-database dump and restore drill (`scripts/restore-drill.sh`), scans images with Trivy (fails on fixable HIGH or CRITICAL findings and on secrets) and writes SBOMs to `.artifacts/sbom/`. `scripts/format.sh` applies the formatter.

Not yet automated: published-contract (OpenAPI) compatibility checks, SQL lint, and Maven dependency signature verification. Future self-hosted pipeline reuses these commands; no Actions or real-money approval.

The disaster-recovery drill is `sh scripts/dr/dr-drill.sh <compose project>` against an open sandbox; `scripts/check-images.sh` runs it after the restore drill. It backs up the four databases in the fixed order, registers the set with the real control plane, verifies it by restoring and recomputing with the other credential, checks the refusals by code, and restores one database ([runbook](../operations/disaster-recovery.md)). It runs no recovery and holds no key.
