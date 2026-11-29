# S23 — cashout

**Design only** | Wagers and risk | P2

Source: Backend Architecture and Microservices v0.1 (03), §5, S23; functional mapping [D25](../../docs/domains/d25.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own early-close quotes and cashout acceptance coordination.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: expiring offers, saga. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
CashoutOffer; OfferVersion; CashoutRequest; RiskHedge; CashoutSaga.

Private logical DB: `db_cashout`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: QuoteCashout; AcceptCashout; CancelCashoutOffer; RecoverCashout.

Published events: CashoutOffered; CashoutAccepted; CashoutRejected; CashoutSettled.

Collaborators: wager-order; exposure-risk; market-publication; transactions; settlement. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Exclusive ticket version versus ordinary settlement; expire/revalidate offer; prevent double payout.

Resolve race or changed market before crediting.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
