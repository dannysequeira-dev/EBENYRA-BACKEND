# Local quality and self-hosted delivery

Owner decision, 2026-11-28: GitHub is source control and PR review only. No GitHub Actions, including self-hosted Actions runners, and no hosted CI/CD. Defer pipeline, runner and registry selection until EBENYRA infrastructure is chosen. Future controller and executors must run on EBENYRA-controlled infrastructure.

Install once per clone: `sh scripts/install-hooks.sh`. Git hooks run local Docker checks before commit, merge commit and push. Pre-push requires a clean worktree and only allows checked-out HEAD; remote UI/API can bypass hooks, so check SHA/evidence before PR/merge. Never use --no-verify.

Git has no native pre-pull hook. Use `sh scripts/pull-checked.sh`: clean tree, pre-check, fast-forward-only pull, post-check. Failed post-check does not roll back fetched commits. Docker absence or failed tests block the operation.

Current checks: Compose config and containerized Markdown lint. Application tests do not exist yet. Before runtime code lands, add a real Compose `test` service running affected format/lint/build/unit/property/contract/integration/security/recovery checks; gate fails if application manifests exist without it. No dummy passing service. Future self-hosted pipeline reuses these commands; no Actions or real-money approval.
