# S20 — player-trading-risk

**Design only** | Wagers and risk | P1

Source: Backend Architecture and Microservices v0.1 (03), §5, S20; functional mapping [D22](../../docs/domains/d22.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own commercial risk segment, review and factors distinct from identity and protection.

## Architecture profile
**Moderate DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: versioned signals, audit. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
PlayerRiskProfile; RiskSignal; RiskScoreVersion; SegmentAssignment; RiskReview.

Private logical DB: `db_player_trading_risk`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: EvaluatePlayerRisk; AssignSegment; RequestRiskReview; OverrideRiskProfile.

Published events: PlayerRiskProfileChanged; TradingSegmentAssigned; PlayerReviewRequested.

Collaborators: wager-order; reporting; operational-limits; trading-operations. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Explain changes, review and expiry; never equate commercial labels to fraud/KYC/RG.

Use approved conservative default if missing; protection remains authoritative.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
