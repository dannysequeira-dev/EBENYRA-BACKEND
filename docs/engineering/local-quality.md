# Local quality and self-hosted delivery

Owner decision, 2026-11-28: GitHub is source control and PR review only. No GitHub Actions, including self-hosted Actions runners, and no hosted CI/CD. Defer pipeline, runner and registry selection until EBENYRA infrastructure is chosen. Future controller and executors must run on EBENYRA-controlled infrastructure.

Install once per clone: `sh scripts/install-hooks.sh`. Git hooks run local Docker checks before commit, merge commit and push. Pre-push requires a clean worktree and only allows checked-out HEAD; remote UI/API can bypass hooks, so check SHA/evidence before PR/merge. Never use --no-verify.

Git has no native pre-pull hook. Use `sh scripts/pull-checked.sh`: clean tree, pre-check, fast-forward-only pull, post-check. Failed post-check does not roll back fetched commits. Docker absence or failed tests block the operation.

`scripts/check-local.sh` (pre-commit, merge commit and push) runs: Compose config, containerized Markdown lint, gitleaks secret scan, Hadolint, and the Compose `test` service against two fresh PostgreSQL clusters, one for the financial services and one for the recovery control plane. `test` runs format check (Spotless), Checkstyle (which bans `float` and `double`), compiler warnings as errors, unit and seeded property tests, SpotBugs, and integration, concurrency, fault-injection, restart and database-guarantee tests, and the
[ArchUnit architecture gate](architecture-testing.md) with its controlled violations. No dummy passing service.

`scripts/check-images.sh` (pre-push) builds every image, boots the synthetic sandbox, runs black-box smoke checks (including that neither database cluster is reachable from the services of the other), runs a per-database dump and restore drill (`scripts/restore-drill.sh`), scans images with Trivy (fails on fixable HIGH or CRITICAL findings and on secrets) and writes SBOMs to `.artifacts/sbom/`. `scripts/format.sh` applies the formatter.

Not yet automated: published-contract (OpenAPI) compatibility checks, SQL lint, and Maven dependency signature verification. Future self-hosted pipeline reuses these commands; no Actions or real-money approval.
