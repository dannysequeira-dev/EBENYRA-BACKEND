# S06 — sports-catalog

**Partly implemented (Spec 010, local and synthetic)** | Sports data | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S06; functional mapping [D06](../../docs/domains/d06.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own sports, competitions, seasons, participants, scoring and period definitions; support manual creation.

## Architecture profile
**Light DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: validated CRUD. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
Sport; Competition; Season; Participant; SportScoringSchema; PeriodDefinition; CatalogRevision.

Private logical DB: `db_sports_catalog`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. PostgreSQL schema in the service's `V1` migration; see below.

## Semantic contracts
Commands/queries: CreateSport; CreateCompetition; RegisterParticipant; SetPeriodSchema; MergeDuplicateParticipant.

Published events: SportRegistered; CompetitionPublished; ParticipantChanged; CatalogSchemaUpdated.

Collaborators: event-lifecycle; sports-feed-adapter. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Canonical internal IDs; aliases are not IDs; merges use audited contracts.

Incomplete definitions remain DRAFT and cannot be published.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.

## Implemented by Spec 010
Manual, versioned sports (scoring, periods, game-event types, statistics), competitions, seasons and participants with
rosters; draft, activation and archive. Not implemented: merging duplicate participants, aliases, feeds.
Operation and limits: [runbook](../../docs/operations/sports-events-markets.md). No publisher, consumer or public API.
