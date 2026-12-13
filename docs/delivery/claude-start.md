# Claude handoff

For current work, read `CLAUDE.md`, [implementation progress](implementation-progress.md) and the
[ADR-026 architecture migration handoff](architecture-migration.md). Stay in plan mode until the
scoped migration spec, plan and tasks are approved. Functional expansion remains suspended until
completion and independent review. ADR-013 governs runtime; ADR-027 governs persistence. Use the actual local
Docker gates and do not claim unrun evidence.

## Historical initial-phase handoff

Read CLAUDE.md, constitution, docs/delivery/owner-approval.md, docs/delivery/README.md, docs/engineering/container-platform.md and specs/001-technology/{spec,plan,tasks}. Owner approved documented scope and implementation. Haiku inventory, Opus planning/review, Sonnet implementation. Start Phase 001 version/ADR evidence, then F0 within approved scope without redundant approval; stop for material changes or unresolved high-risk decisions. Run docker compose run --rm lint; verify actual runtime/tool versions and container checks. No real money, unapproved provider or fabricated evidence. Source 01 is in owner library, not repo; review before detailed rules. English only.

## Local quality and self-hosted delivery
Owner decision 2026-11-28: no GitHub Actions, including self-hosted runners, and no hosted CI/CD. GitHub is source control/PR review only. Mandatory local Docker checks before commit, push, PR, merge and pull. Install repo hooks with scripts/install-hooks.sh; publish with scripts/push-checked.sh (it runs both gates first unless valid evidence for that exact commit exists; pre-push only verifies that evidence); use scripts/pull-checked.sh because Git has no native pre-pull hook. Future pipeline controller and executors must be self-hosted on EBENYRA infrastructure, to be selected later. See docs/engineering/local-quality.md.
