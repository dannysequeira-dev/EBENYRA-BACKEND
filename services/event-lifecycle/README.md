# S07 — event-lifecycle

**Partly implemented (Spec 010, local and synthetic)** | Sports data | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S07; functional mapping [D07](../../docs/domains/d07.md), [D10](../../docs/domains/d10.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own fixtures, sporting lifecycle, source authority, parent/child/related events and families.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: state machine, outbox. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
Event; EventParticipant; EventStatusHistory; SourceAuthority; ManualOverride; EventRelationship; FamilyLink.

Private logical DB: `db_event_lifecycle`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. PostgreSQL schema in the service's `V1` migration; see below.

## Semantic contracts
Commands/queries: CreateEventManual; RescheduleEvent; ApplyProviderStatus; SetManualStatus; LinkEvents; SuspendEventPublication.

Published events: EventCreated; EventScheduled; EventInProgress; EventEnded; EventPostponed; EventCancelled; EventFamilyChanged.

Collaborators: sports-catalog; sports-feed-adapter; market-publication; official-results. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Sporting status is not availability; preserve provenance and priority; audited transitions and explicit relationship semantics.

Duplicates and reordered updates do not regress states; manual events work without feeds.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.

## Implemented by Spec 010
Manual fixtures, the sporting lifecycle, reschedules, history, parent/child, related and family links, ALL/LIVE/UPCOMING
queries and durable lifecycle facts. [API contract](../../specs/010-sports-events-markets/contracts/event-lifecycle.md).
Not implemented: provider status, source authority, manual overrides of a feed, publication suspension.
Operation and limits: [runbook](../../docs/operations/sports-events-markets.md). No publisher, consumer or public API.
