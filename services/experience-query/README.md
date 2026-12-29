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
LIVE), `GET /v1/events/{eventId}/markets` and `GET /v1/markets/{marketId}/prices` to a caller of one book. Event cards
carry bounded main markets; every offer states its classification, line role and freshness
([contract](../../specs/011-odds-pricing-realtime/contracts/board-query-realtime.md)). An event that is off, lapsed, finished,
distrusted or of another book is not listed and is answered as unknown. An offer is locked unless it is open, belongs
to the shown board revision and has not expired. A profile whose unlocked offers name more than one calculation
is locked as a whole. A player is offered the book's configured `MAIN` profile only; a book without one offers no
price.

Player reads: the event list (filters for view, sport, competition, season and start; ordered by start; cursor), event
detail, an event's markets (paged), sports navigation with live counts, and the competitions and seasons on offer. Names,
classification and starts are cached from event lifecycle (S07) and the sports catalogue (S06) with read-only
credentials, in the background; an event is shown only with the card of its board revision. A page is not a stable
snapshot across requests.

The view rebuilds itself from the S14 snapshot when the log cannot continue its position. After a restore of S14, S07
or S06, which nothing detects, an operator runs `POST /internal/v1/projection/rebuild`; see
`docs/operations/facts-transport.md`. Without a broker address no listener runs, so an unfinished rebuild is finished
only by an operator. A block left after its cause is gone shows in no meter. A player scope outside the projection
scopes is not refused at start. The default sandbox has no broker, so this view stays empty there.

Live changes: list and market reads hand out a stream position, and `GET /internal/v1/stream` (permission
`stream:read`, for the realtime gateway) returns what changed since it, or says to read the view again. Each page of
a list carries its own position: follow from the first page's, or a change between two pages is missed. A change may be
told twice. The log is
per book, keeps the last 10,000 entries, and starts a new epoch on every start, rebuild or block; with more than one
replica this and clock differences must be settled first.

Open: a published schema of the stream.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.

## Realtime sessions (sandbox only, owner decision 2026-12-27)

A reader opens a session for one of its books (`POST /v1/realtime/sessions`) and gets a ticket that the live gateway
redeems once within 30 seconds. The session lasts 5 minutes at most, can be revoked by the caller that opened it, and
ends when that credential is rotated, expires or loses the book. `GET /internal/v1/stream` reads only on behalf of a
session: the book is the session's. Opening, redeeming and revoking are logged by session, caller and book, never
with the ticket. After a database restore, delete the sessions: a restore can bring back a revoked one for its last
minutes. All players of the sandbox share one credential and therefore one limit. At most 200 live sessions of a caller in a book (approximate under concurrency).

This is not an identity provider or an authorization authority. A session stands for a workload credential, not for a
person, and the future Identity service replaces it.
