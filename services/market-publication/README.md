# S14 — market-publication

**Board on/off built for development use (Spec 011 T402, part)** | Markets and pricing | P0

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

Published events: MainLineAssigned; MarketOpened; MarketSuspended; MarketResumed; MarketClosed; MarketVersionPublished.

Collaborators: event-lifecycle; sports-feed-adapter; trading-operations; pricing-engine; market-catalog; operational-limits; bet-quote; wager-order. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Publish coherent snapshots; only open with required fresh dependencies; server-authoritative recheck.

Loss of required authority suspends affected markets and blocks acceptance.

## Implemented (Spec 011)
Internal API `/internal/v1/board/events/{eventId}`: put an event on or off the board of a book, and read the intent
with its current visibility. An event is off by default. Putting it on needs the seen board revision and a fresh S07
read showing a scheduled or running event; the statement counts for `max-authority-age` (60 s, at most 5 min).
Taking it off needs no other service.

While an event is on and its authority counts, S14 asks S07 again after half the authority age; a change of status is
seen then. Authority that lapsed (an S07 outage) or was withdrawn is never restored by itself: the event keeps the
intent `ON_BOARD`, is not visible, and an operator puts it on again at the seen revision. A sporting
pause is not lapsed authority: a fresh read of a resumed event within the authority age shows it again, at a new board
revision and without its old offers. Of two overlapping commands, the one that commits last states the authority time. Open: the sweep reads owners
one after another without a total deadline or fairness between tenants; there is no list or metric of lapsed events; a
renewal writes a fact about every half authority age per visible event and no retention of facts is decided. `POST /internal/v1/publications` offers one S12 generation as a whole, for an event that is on the board at the seen
revision, when every market is defined at the priced revision and every price is current. Offered markets of an earlier
generation that it does not cover are suspended. `GET /internal/v1/offers/{marketId}` says what is offered and whether
it is available now. An offer counts only at the board revision it was published under: taking the event off and on, or a change of the
S07 event seen since, needs a new publication with new prices. A profile offers one calculation of an event at a time:
publishing another suspends every open market that it does not cover. An offer is not renewed: it ends after
`max-authority-age`. Owner reads of a publication have no total deadline yet, and every restored board is taken off before
use. Putting an event on again, even when it is on, also raises the board revision,
so its offers need publishing again. Offers locked by a board change keep the stored state `OPEN` with no fact of
their own: a consumer compares the offer's board revision with `EventBoardChanged`. The S13 instruction and main
pointer are not pinned yet.
`POST /internal/v1/offers/{marketId}` lets a trader suspend, resume or close one offer. Suspending and closing need no
other service. A hold stays through later publications; resuming checks the market and price again and refuses when
another calculation is offered or the published price no longer stands. Closing is final, and a calculation that
contains a closed market is refused as a whole. A sweep records offers that expired or were published before a board
change; availability never depends on it.

`GET /internal/v1/board/snapshot` pages the boards of one scope with their offers, for a consumer that builds or
repairs its view; it shows selections only, never the inputs of a price. A consumer takes facts from before its first
page, because an event added behind the cursor appears only through them; ignores a board or offer row with an older
revision than it holds; keeps the later `authorityUntil` at an equal board revision, since a renewal does not raise it;
and starts a new view after S14 is restored, because revisions can repeat. A page is bounded in events, not in offers
or bytes (open).

With `ebenyra.broker.relay` S14 relays its board and offer facts to S35. With a broker configured (ADR-028), S14 consumes S07 facts, which only lower availability; the sandbox does not
configure one yet.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.

Publishing needs `publications:write`, apart from `board:write`. A publication key is answered once: a refusal
(invalid, conflicting or unknown input) is kept under it and replayed, so a caller that lost an answer can rely on
what the key says later; only an unavailable owner records nothing. A new attempt after a refusal needs a new key.
This does not hold across a restore of this database: keys answered after the backup are forgotten, and a publication
that had succeeded can then be refused under its old key.
