# EBENYRA Backend — Claude Code operating contract

Owner: Danny Sequeira. Phase 000 is documentation only. Owner approved documented implementation scope on 2026-11-28; see docs/delivery/owner-approval.md. Do not modify EBENYRA-FRONTEND.

## Language
Use English for every repository artifact, spec, ADR, code identifier, comment, test description, commit, PR and technical report, regardless of the language used by the owner. Future customer-facing localization is separate.

## Required context
Read .specify/memory/constitution.md, docs/architecture/README.md, docs/adr/README.md, docs/roadmap.md and docs/engineering/claude-workflow.md. Load only affected services/<service>/README.md, docs/domains/ entries and knowledge references; use docs/sources/README.md for source authority. Never ingest the entire corpus unnecessarily. Cite exact paths and sections.

## Architecture
Every service follows the profile in ADR-018, ADR-020 and its service card. Read docs/architecture/service-profiles.json and docs/adr/ADR-026-modular-service-architecture.md. Rich DDD (Full DDD) requires the physical, language-neutral module boundaries in docs/engineering/modular-service-architecture.md; other profiles retain docs/engineering/hexagonal-architecture.md. ADR-013 governs the approved runtime (Java, Spring Boot, Maven); ADR-027 and the service registry govern persistence. Use ORM-first (Jakarta Persistence/Hibernate) only for S01, S03, S06, S10 and S15, with explicit JDBC where justified; other persistent Java services retain JdbcClient. Never move business decisions into SQL, ORM callbacks or database procedures. Keep database integrity protections. No language, profile or service-wide persistence change without an accepted ADR.

Before designing or changing a service load ddd-hexagonal and architecture-testing. Use service-architecture-migration before structural changes and saga-outbox-inbox for distributed mechanisms. The architecture gate (tests/architecture and local Docker checks) remains mandatory: register every deployable and module, add positive and controlled-negative fixtures, never freeze/exclude violations or weaken existing rules. Keep domain-core framework-free, explicit application-service contracts, separate persisted/message representations, constructor injection, and no cross-service imports. Keep UnitOfWork, financial and recovery guarantees.

Functional expansion is suspended pending the ADR-026 migration and independent review. Read docs/delivery/architecture-migration.md and docs/delivery/implementation-progress.md before resuming. This governance change does not implement ORM or the modular migration, approve new languages, or grant G3/G6 sign-off. Obtain scoped spec/plan/tasks approval before modifying production code.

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
Owner decision 2026-11-28: no GitHub Actions, including self-hosted runners, and no hosted CI/CD. GitHub is source control/PR review only. Mandatory local Docker checks before commit, push, PR, merge and pull. Install repo hooks with scripts/install-hooks.sh; publish with scripts/push-checked.sh (it runs both gates first unless valid evidence for that exact commit exists; pre-push only verifies that evidence); use scripts/pull-checked.sh because Git has no native pre-pull hook. Future pipeline controller and executors must be self-hosted on EBENYRA infrastructure, to be selected later. See docs/engineering/local-quality.md.
Load quality-gates and docker-platform skills. Never create Actions workflows.

## Knowledge graph (optional)
Graphify is a local navigation aid, never an authority: accepted ADRs, specs, source and tests decide, and every finding is verified in the cited file. Rules: docs/engineering/knowledge-graph.md.
- Run `sh scripts/graphify.sh status` before relying on it. If it is not FRESH, run `update` or use normal search.
- For broad architecture, dependency and impact questions, start with bounded `sh scripts/graphify.sh query "<question>" --budget 2000 --depth 2`, `explain`, `path` or `affected` (pipe `affected` through `head`); plain `graphify` commands read an unmaintained graph. For a known file, just read it.
- HTTP, event and SQL relationships, Markdown and migrations are not in the graph. Read financial, recovery and security code directly.
- Refresh only through scripts/graphify.sh (this replaces the generic refresh script here). Never run `graphify claude install`, `graphify hook install`, semantic extraction or community labelling.
