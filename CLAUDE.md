# EBENYRA Backend — Claude Code operating contract

Owner: Danny Sequeira. Phase 000 is documentation only. Do not write application code until the owner explicitly approves the applicable specification and plan. Do not modify EBENYRA-FRONTEND.

## Language
Use English for every repository artifact, spec, ADR, code identifier, comment, test description, commit, PR and technical report, regardless of the language used by the owner. Future customer-facing localization is separate.

## Required context
Read .specify/memory/constitution.md, docs/architecture/README.md, docs/adr/README.md, docs/roadmap.md and docs/engineering/claude-workflow.md. Load only affected services/<service>/README.md, docs/domains/ entries and knowledge references; use docs/sources/README.md for source authority. Never ingest the entire corpus unnecessarily. Cite exact paths and sections.

## Delegation
Main model: opusplan. Plan with Opus; execute approved work with Sonnet. Delegate routine exploration to repo-reader (Haiku) or Explore (Haiku). Use architect (Opus) for boundaries and ADRs; risk-reviewer (Opus) for math; operator-reviewer (Opus) for workflows; security-reviewer (Opus) for critical security and money review; backend-implementer (Sonnet) for approved tasks. Explicitly use the named agent, not an expensive general-purpose agent for simple reading. Verify actual model assignment locally. Do not send confidential context to unapproved providers or change global settings.

## Invariants
Private DB per service; one writer; immutable accepted ticket snapshots; shared payoff semantics; idempotency; persisted sagas; mandatory guards fail closed; Grafana from F0; Google OIDC/local identity under policy. No premature stack choice, floats for money, hidden balance edits, RG/KYC bypass, invented house rules, or unsafe production claims.

## Delivery
Read spec and approved ADRs; inventory with reader; plan with architect and applicable skills; present dependencies, tests, risks and rollback; stop for owner approval. Then implement only the approved slice with Sonnet. Run relevant checks; record actual results; request independent review and owner permission before pushing/merging. Keep specs, tasks and ADRs current. No fabricated benchmarks, tests or completion claims.

## Delivery blueprint
Before any new phase, read docs/delivery/README.md and docs/delivery/claude-start.md. Use the corresponding spec.md, plan.md and tasks.md as proposed starting points. Existing approval requirements remain unchanged.
