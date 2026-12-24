# S10 — market-catalog

**Partly implemented (Spec 010, local and synthetic)** | Markets and pricing | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S10; functional mapping [D11](../../docs/domains/d11.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own market types, concrete markets, selection identity, periods and line types.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: canonical specifiers. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
MarketTypeDefinition; Market; Selection; SpecifierSchema; MarketTemplate; MarketRevision.

Private logical DB: `db_market_catalog`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. PostgreSQL schema in the service's `V1` migration; see below.

## Semantic contracts
Commands/queries: RegisterMarketType; CreateMarket; AddSelection; ValidateSpecifier; ArchiveMarketDefinition.

Published events: MarketDefined; SelectionDefined; MarketArchived; MarketTemplateChanged.

Collaborators: event-lifecycle; pricing-engine; market-publication. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Unique event/type/canonical specifiers; distinct point lines are distinct markets; versioned settlement rule and period required.

Incomplete or invalid market cannot be offered.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.

## Implemented by Spec 010
Versioned market types and templates, concrete markets with typed specifiers, selections, canonical identity and
definition facts. [API contract](../../specs/010-sports-events-markets/contracts/market-catalog.md). Not implemented:
prices, availability, offers, automatic market generation, settlement rules.
Operation and limits: [runbook](../../docs/operations/sports-events-markets.md). No publisher, consumer or public API.
