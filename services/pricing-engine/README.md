# S12 — pricing-engine

**Design only** | Markets and pricing | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S12; functional mapping [D13](../../docs/domains/d13.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own price versions, margins, odds ladders, push-aware derivatives and approved pricing strategies.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: pure mathematics, immutable snapshots. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
PricingRequest; ProbabilitySnapshot; PricingPolicySnapshot; PriceBook; PriceVersion; PricingExplanation.

Private logical DB: `db_pricing_engine`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: CalculatePrice; DeriveMarketPrices; PublishPriceVersion; RepriceFromReference; ValidateMarginBand.

Published events: PriceVersionPublished; PricingRejected; DerivedMarketsRepriced.

Collaborators: probability-model; market-catalog; tenancy-policy; trading-operations; market-publication. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Publish coherent atomic selection batches; validate post-rounding margin; record strategy/model/policy/source; no historical repricing.

Reject invalid prices; signed manual prices still require validation.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
