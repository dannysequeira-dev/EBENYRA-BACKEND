# S19 — exposure-risk

**Design only** | Wagers and risk | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S19; functional mapping [D21](../../docs/domains/d21.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own scenario exposure, liability, capital pool and risk reservation.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: joint scenario calculation, serialized reservations. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
RiskBook; ScenarioPosition; RiskReservation; ExposurePolicySnapshot; LiabilitySnapshot; PositionEvent.

Private logical DB: `db_exposure_risk`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: EvaluateExposure; ReserveExposure; CommitExposure; ReleaseExposure; RebuildPositions.

Published events: ExposureReserved; ExposureCommitted; ExposureReleased; ExposureThresholdReached.

Collaborators: wager-order; bet-product-rules; operational-limits; event-lifecycle; settlement. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Shared payout semantics, accepted snapshots and joint scenario coverage; concurrent reserves cannot exceed cap; conservative bound if incomplete.

Reject new affected exposure when authority or coverage is absent; preserve unresolved reservations until recovery.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
