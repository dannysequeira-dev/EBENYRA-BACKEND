# S22 — settlement

**Design only** | Wagers and risk | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S22; functional mapping [D24](../../docs/domains/d24.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own leg outcomes, ticket settlement, payout instructions and resettlement.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: versioned states, saga, outbox and inbox. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
SelectionOutcome; SettlementCase; TicketSettlement; SettlementVersion; PayoutInstruction; ResettlementCase.

Private logical DB: `db_settlement`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: SettleSelections; SettleTicket; ReSettleTicket; VoidTicket; GetSettlementEvidence.

Published events: SelectionSettled; TicketSettlementCalculated; TicketPaid; TicketResettled; SettlementHeld.

Collaborators: official-results; wager-order; bet-product-rules; transactions; operations; exposure-risk. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Confirmed result and accepted rule versions; unique ticket/settlement version; linked reversals, no double payment.

Hold disputed results or pending money; retry idempotently and reconcile.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
