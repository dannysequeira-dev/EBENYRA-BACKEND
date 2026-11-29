# S14 — market-publication

**Design only** | Markets and pricing | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S14; functional mapping [D16](../../docs/domains/d16.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own offered status, suspension, current publication snapshot, live delay and dependency freshness.

## Architecture profile
**Simplified Architecture / CQRS / Orchestration** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: state machine, CQRS, fail-closed, outbox. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
OfferedMarket; PublicationVersion; AvailabilityRule; SuspendReason; LiveDelayPolicy; FeedDependency; PublicationCursor.

Private logical DB: `db_market_publication`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: PublishMarketSnapshot; SuspendMarket; ResumeMarket; CloseMarket; ValidateAcceptableVersion; SetLiveDelay.

Published events: MarketOpened; MarketSuspended; MarketResumed; MarketClosed; MarketVersionPublished.

Collaborators: event-lifecycle; sports-feed-adapter; trading-operations; pricing-engine; market-catalog; operational-limits; bet-quote; wager-order. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Publish coherent snapshots; only open with required fresh dependencies; server-authoritative recheck.

Loss of required authority suspends affected markets and blocks acceptance.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
