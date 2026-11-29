# EBENYRA Backend — Claude Code operating contract

Owner: Danny Sequeira. Phase 000 is documentation only. Owner approved documented implementation scope on 2026-11-28; see docs/delivery/owner-approval.md. Do not modify EBENYRA-FRONTEND.

## Language
Use English for every repository artifact, spec, ADR, code identifier, comment, test description, commit, PR and technical report, regardless of the language used by the owner. Future customer-facing localization is separate.

## Required context
Read .specify/memory/constitution.md, docs/architecture/README.md, docs/adr/README.md, docs/roadmap.md and docs/engineering/claude-workflow.md. Load only affected services/<service>/README.md, docs/domains/ entries and knowledge references; use docs/sources/README.md for source authority. Never ingest the entire corpus unnecessarily. Cite exact paths and sections.

## Architecture
Every service follows the profile in docs/adr/ADR-018-architecture-patterns.md; its service card states it. Before designing or changing a service load the ddd-hexagonal skill, docs/engineering/domain-driven-design.md and docs/engineering/hexagonal-architecture.md. ArchUnit (tests/architecture, docs/engineering/architecture-testing.md, architecture-testing skill) is a mandatory gate: register each new service, add a controlled violation with each rule, and never freeze or exclude a violation. Functional expansion stays suspended while docs/delivery/implementation-progress.md shows the architecture correction in progress.

## Delegation
Main model: opusplan. Plan with Opus; execute approved work with Sonnet. Delegate routine exploration to repo-reader (Haiku) or Explore (Haiku). Use architect (Opus) for boundaries and ADRs; risk-reviewer (Opus) for math; operator-reviewer (Opus) for workflows; security-reviewer (Opus) for critical security and money review; backend-implementer (Sonnet) for approved tasks. Explicitly use the named agent, not an expensive general-purpose agent for simple reading. Verify actual model assignment locally. Do not send confidential context to unapproved providers or change global settings.

## Invariants
Private DB per service; one writer; immutable accepted ticket snapshots; shared payoff semantics; idempotency; persisted sagas; mandatory guards fail closed; Grafana from F0; Google OIDC/local identity under policy. No premature stack choice, floats for money, hidden balance edits, RG/KYC bypass, invented house rules, or unsafe production claims.

## Delivery
Read spec and approved ADRs; inventory with reader; plan with architect and applicable skills; present dependencies, tests, risks and rollback; proceed within approved scope, stopping for material changes or unresolved high-risk decisions. Then implement only the approved slice with Sonnet. Run relevant checks; record actual results; request independent review and owner permission before pushing/merging. Keep specs, tasks and ADRs current. No fabricated benchmarks, tests or completion claims.

## Delivery blueprint
Before any new phase, read docs/delivery/README.md and docs/delivery/claude-start.md. Use the corresponding spec.md, plan.md and tasks.md as proposed starting points. Recorded approval authorizes Phase 001/F0; retain constitution and release gates.

## Mandatory tooling

Load quality-gates, docker-platform and relevant language/API/data skills before implementation. Every deployable has a Dockerfile and independent image. Run actual lint and container checks; see docs/engineering/container-platform.md.

## Local quality and self-hosted delivery
Owner decision 2026-11-28: no GitHub Actions, including self-hosted runners, and no hosted CI/CD. GitHub is source control/PR review only. Mandatory local Docker checks before commit, push, PR, merge and pull. Install repo hooks with scripts/install-hooks.sh; use scripts/pull-checked.sh because Git has no native pre-pull hook. Future pipeline controller and executors must be self-hosted on EBENYRA infrastructure, to be selected later. See docs/engineering/local-quality.md.
Load quality-gates and docker-platform skills. Never create Actions workflows.
