# S35 — experience-query

**Board and price projection built for development use (Spec 011 T501, part)** | Operations and read models | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S35; functional mapping [D06](../../docs/domains/d06.md), [D07](../../docs/domains/d07.md), [D11](../../docs/domains/d11.md), [D16](../../docs/domains/d16.md), [D19](../../docs/domains/d19.md), [D26](../../docs/domains/d26.md) (read projections only). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own read models of sports, event boards, prices, tickets and display balance; no canonical writes.

## Architecture profile
**Simplified Architecture / CQRS / Orchestration** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: pure CQRS, event-driven projection, freshness metadata. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
EventCardReadModel; MarketBoardReadModel; PlayerTicketView; WalletDisplayView; ProjectionCursor; ViewVersion.

Private logical DB: `db_experience_query`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: GetEventBoard; GetPlayerTicketHistory; GetDisplayBalance; RebuildProjection.

Published events: ReadModelLagDetected.

Collaborators: sports-catalog; event-lifecycle; pricing-engine; market-publication; wager-order; wallet. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Tenant/book access and explicit freshness; visual balance/price is not authority for acceptance.

Mark degraded data and disable unsafe interaction if lag exceeds approved threshold.

## Implemented (Spec 011)
Consumes the S14 board and offer facts (ADR-028) with its own inbox and serves `GET /v1/events` (view ALL, UPCOMING or
LIVE) and `GET /v1/events/{eventId}/markets` to a caller of one book. An event that is off, lapsed, finished,
distrusted or of another book is not listed and is answered as unknown. An offer is locked unless it is open, belongs
to the shown board revision and has not expired. A profile whose unlocked offers name more than one calculation
is locked as a whole. Open: the offers of every profile of the book are returned, with no player entitlement to a
profile, which must be resolved before a gateway exposes this; names, sports, competitions and navigation; ordering by start;
the replay log and stream cursor; after a restore of either service an operator runs `POST /internal/v1/projection/rebuild`, which reads the S14 snapshot
and keeps the view closed until it is complete; nothing detects the need yet. **After an S14 restore the rebuild is not
enough yet**: facts from before the restore that are still in the log carry higher revisions and can show a withdrawn
event again until its old authority ends. A player scope outside the projection scopes is not refused at start; market groups; the sandbox has no broker yet, so this view stays empty there.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
