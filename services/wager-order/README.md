# S17 — wager-order

**Design only** | Wagers and risk | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S17; functional mapping [D19](../../docs/domains/d19.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own bet orders, immutable accepted tickets, wagers and legs; coordinate authoritative reservations.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: persisted orchestrated saga, state machine, outbox and inbox. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
BetOrder; BetTicket; Wager; LegSnapshot; PlacementSaga; AcceptanceEvidence; DelayDeadline.

Private logical DB: `db_wager_order`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: PlaceBet; CancelPendingOrder; ConfirmPlacement; GetBetStatus; RecoverPendingPlacement.

Published events: BetPlacementRequested; BetAccepted; BetRejected; BetVoided; PlacementRecoveryRequired.

Collaborators: identity; player-account; compliance; responsible-gaming; integrity; bet-quote; market-publication; exposure-risk; transactions; promotions. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Idempotency and immutable accepted terms; ACCEPTED only with durable money, journal, risk and RG receipts.

Unknown/partial commit enters RECOVERING; query receipts, complete or compensate, never expose partial acceptance.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
