# S08 — sports-feed-adapter

**Design only** | Sports data | P1

Source: Backend Architecture and Microservices v0.1 (03), §5, S08; functional mapping [D08](../../docs/domains/d08.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Normalize provider observations and manage mapping, sequence, cursor, lag and provider health.

## Architecture profile
**Hexagonal / Functional Core / Adapters** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: anti-corruption layer, DTO mapping, outbox. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
ProviderConnection; ProviderCursor; ProviderMessage; ExternalIdMap; DeadLetterRecord; FeedHealth.

Private logical DB: `db_sports_feed_adapter`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: ConnectProvider; IngestMessage; ReplayCursor; MapExternalId; DeclareProviderDegraded.

Published events: CanonicalFixtureProposed; CanonicalStatusProposed; CanonicalResultProposed; FeedDegraded; FeedRecovered.

Collaborators: sports-catalog; event-lifecycle; official-results. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Authenticate, deduplicate and preserve source evidence; propose, never directly write canonical records.

Suspend only dependent markets on required source failure; independent manual operation remains available.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
