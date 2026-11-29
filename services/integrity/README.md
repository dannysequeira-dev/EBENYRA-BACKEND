# S31 — integrity

**Design only** | Operations and read models | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S31; functional mapping [D32](../../docs/domains/d32.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own integrity signals, investigation and explainable restrictions.

## Architecture profile
**Moderate DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: investigation workflow, signal rules. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
IntegritySignal; RiskAlert; InvestigationCase; RestrictionDecision; EvidenceRef; WatchlistEntry.

Private logical DB: `db_integrity`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: EvaluateSignal; OpenCase; ApplyIntegrityRestriction; CloseInvestigation; GetBlockingRestriction.

Published events: IntegrityAlertRaised; IntegrityRestrictionApplied; IntegrityRestrictionLifted.

Collaborators: identity; wager-order; market-publication; sports-feed-adapter; player-account; compliance. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Fraud not equivalent to sharp/VIP; evidence, duration, review and retention; no direct data manipulation.

Critical restriction issued through owner contract, never cross-DB rewrite.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
