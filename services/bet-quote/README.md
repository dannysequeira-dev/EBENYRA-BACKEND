# S16 — bet-quote

**Design only** | Wagers and risk | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S16; functional mapping [D18](../../docs/domains/d18.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own temporary prevalidation and quote snapshot, potential payout and explanatory constraints.

## Architecture profile
**Simplified Architecture / CQRS / Orchestration** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: light orchestration, DTO and CQRS, idempotency. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
Quote; QuoteLeg; QuoteSnapshot; QuoteExpiry; ValidationExplanation.

Private logical DB: `db_bet_quote`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: CreateQuote; RefreshQuote; ValidateBetslip; ExplainRequote.

Published events: QuoteCreated; QuoteExpired.

Collaborators: market-publication; bet-product-rules; pricing-engine; operational-limits; player-trading-risk; promotions. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Quote expires and cannot guarantee acceptance; revalidate all guards; respect price-change consent.

Incomplete quote returns explicit unavailability, never partial success.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
