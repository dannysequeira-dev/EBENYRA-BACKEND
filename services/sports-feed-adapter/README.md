# S08 — sports-feed-adapter

**Built for development use (Spec 011 T301–T302): synthetic providers only** | Sports data | P1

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

## Implemented (Spec 011)
Partner API `/v1/partner/odds`: `POST /proposals`, `POST /snapshots`, `GET /proposals/{receiptId}`,
`GET /streams/{streamId}`. The authenticated caller is the provider. Internal API `/internal/v1/feed`: versioned
mappings checked against the S10 market, and accepted unexpired proposals per market. One configured stream can be
pulled as server-sent events with `Last-Event-ID` (`ebenyra.feed.pull`, off by default).

A push body is at most 256 KiB. A provider message is one flat object that names its tenant and book. The
current proposals of a market are the latest of each provider market, unexpired and from a stream without a gap.
A message with a newer sequence that is refused opens a gap. A snapshot states every mapped market of its stream.
Refusal records are capped per provider and minute; each provider is also limited to `ebenyra.feed.requests-per-minute` (1200) requests
per instance, answered 429. Stream health states when something was last accepted and whether the stream is idle.
The partner interface is `contracts/feed/partner-odds.v1.openapi.json`, with a sample beside it. A message is recorded with its sequence before it is acknowledged; accepted means accepted for processing. A later or refused
sequence marks a gap until every message up to it (at most 10,000 ahead), or a full snapshot at or after it, is
accepted. An expired or otherwise refused message
does not advance the stream, so a pulled stream that meets one stays there until the provider pushes a full snapshot.
A market that changes after its mapping was registered is not rechecked here: consumers check the pinned revision.
Refusal records are not pruned. Not implemented: more than one
pulled stream, health for an idle feed (consumers must check `expiresAt`), a relay of the facts, and any consumer: nothing acts on a proposal before S13.

Open limits: content rejected before processing (malformed JSON, invalid odds) opens no gap on push, so the
previous price stands until it expires. A mapping is retired by appending its next version with `retired: true`; its quotes stop counting and no snapshot
states it. The revision fields of that body are required and ignored. A pull response above 256 KiB fails without marking the stream. Concurrency, restart and
outbox-failure behaviour are not tested.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
