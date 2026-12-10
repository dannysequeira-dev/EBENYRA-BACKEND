# S10 — market-catalog

**Design only** | Markets and pricing | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S10; functional mapping [D11](../../docs/domains/d11.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own market types, concrete markets, selection identity, periods and line types.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: canonical specifiers. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
MarketTypeDefinition; Market; Selection; SpecifierSchema; MarketTemplate; MarketRevision.

Private logical DB: `db_market_catalog`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: RegisterMarketType; CreateMarket; AddSelection; ValidateSpecifier; ArchiveMarketDefinition.

Published events: MarketDefined; SelectionDefined; MarketTemplateChanged.

Collaborators: event-lifecycle; pricing-engine; market-publication. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Unique event/type/canonical specifiers; distinct point lines are distinct markets; versioned settlement rule and period required.

Incomplete or invalid market cannot be offered.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
