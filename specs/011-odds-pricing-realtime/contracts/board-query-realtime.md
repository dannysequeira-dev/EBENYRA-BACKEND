# S14 / S35 / gateways — availability, query and live distribution

Proposed contract v1. Authority: existing S07 fixture state contract, S10
definition contract, docs/delivery/gateway-realtime.md, scope.md D011-9–12.

## Independent states

S07 authoritative sporting state: DRAFT, SCHEDULED, IN_PROGRESS, SUSPENDED,
POSTPONED, ENDED, CANCELLED, ABANDONED, using exact existing allowed transitions.
Do not change S07 transitions or infer IN_PROGRESS from time. Never conflate
S07 SUSPENDED with market suspension. S14 persists explicit desired board
state ON_BOARD / OFF_BOARD per (tenant, book, event), versioned reason/actor,
and an effective state computed with authoritative fixture/readiness evidence,
timestamps, price/dependency expiry and publication revision. Default
OFF_BOARD until authorized. Book profiles affect offer visibility and pricing,
not global sporting state.

| Sporting state | Board intent | Schedule discovery | Live discovery | Offer availability |
| --- | --- | --- | --- | --- |
| SCHEDULED | ON_BOARD, eligible/current | Yes | No | Per market, valid fresh offer only |
| IN_PROGRESS | ON_BOARD, eligible/current | No | Yes | Per market, valid fresh offer only |
| SCHEDULED / IN_PROGRESS | OFF_BOARD | No | No | Locked |
| SUSPENDED / POSTPONED / DRAFT | Any | No | No | Locked; require revalidation |
| ENDED / CANCELLED / ABANDONED | Any | No | No | Closed; cannot reopen via board toggle |
| Any stale/unknown required authority | Any | No unsafe discovery | No unsafe discovery | Locked/stale |

An ON_BOARD event with a temporarily suspended individual market remains on
the board while the sporting/board state is eligible and authoritative; the
individual market's prices lock. An event may have zero available selections
temporarily; do not count open markets as live fixtures. If freshness of
board/event authority itself cannot be established, fail closed; distinguish
intent, effective visibility, and price/market freshness. Last known cached
display can be stale ONLY for an already authorized view with locked
selections; no new invisible event discovery. Returning stale data must never
look actionable. On OFF_BOARD take effect in S14 transaction, durable fact and
new revision; S35 removes event from newly read boards and emits an
invalidation with locked availability to pre-authorized loaded event views.
Propagation is asynchronous; UI contract demands immediate lock on receiving
the invalidation, and lock when cursor/gap/freshness/connection is degraded.
No claim of instantaneous distributed effect. S14's current owner read is
authoritative for an eventual acceptance recheck (not implemented here).
Re-onboard is explicit authorized command on current expected board revision,
valid sporting state and fresh compatible prices/dependencies. Restore, old
price completion, source recovery or a stale ON_BOARD fact cannot silently
reopen. Resume after sporting pause requires fresh revalidation and explicit
resume if prior offers suspended; terminal state stays terminal.

Market states OPEN / SUSPENDED / CLOSED with reason, actor or source,
validUntil, price version, publication version, dependency revisions,
effective timestamp. Close is terminal for that offer under terminal fixture;
no destructive delete. Market publication is coherent selection batch, and
main/derived generation is all-or-unavailable. Track pinned S07/S10
revision, S12 price and policy/model/source versions, S13 instruction and main
pointer, scope, expected board version; revalidate before publishing, local
transaction and outbox, compare monotonic versions. Owner calls bounded;
failure locks affected offer, not implicit reuse. A changed dependency
invalidates prior offer after its freshness bound; proactively consume
facts and run bounded expiry checks even when idle. No distributed ACID;
explicit failure/race tests prove fail-closed semantics.

## Scoped read API via API Gateway

GET endpoints use authenticated player/sandbox book entitlement (no player
account service created), explicit tenantId/bookId verified, authorized profile
(default MAIN), optional sport/competition/season IDs, bounded filters.
Use same error shape as platform; cross-scope or off-board detail returns
generic not found, no existence leak. Staff can read separate internal views
with appropriate role. No arbitrary book/profile selection by client.
Provider/staff/player namespaces distinct.

| GET path | Contract |
| --- | --- |
| /v1/sports/navigation | Visible sport hierarchy, competition/season metadata, distinct liveEventCount, hasLive, server deterministic order: hasLive first then configured stable sort/id. Scoped independently of selected board filters. |
| /v1/sports/{id}/competitions | Sports competitions/leagues/tournaments, permitted scopes, bounded list. |
| /v1/competitions/{id}/seasons | Seasons/editions, pinned catalog metadata; no bracket results. |
| /v1/events | view=ALL (visible scheduled + live), UPCOMING (SCHEDULED), LIVE (IN_PROGRESS), sportId, competitionId, seasonId, startFrom inclusive/startTo exclusive, limit, opaque cursor. |
| /v1/events/{id} | Visible event, participants, schedule/lifecycle status, effective board/market summary, current main market IDs and price versions. |
| /v1/events/{id}/markets | group=MAIN, DERIVATIVES, GAME_PROPS, PLAYER_PROPS, OTHER or ALL; typed family/filter/period/participant, bounded cursor. |
| /v1/markets/{id}/prices | Current published price snapshot with selection IDs, exact/display odds, effective state, freshness and publication version. |
| /v1/staff/trading/history | Authorized audit history, filters/versions; never in player response. The ticker snapshot is in staff-ticker.md. |

Example player flow: `GET /v1/events?view=LIVE&sportId=<id>&competitionId=<id>`.
Omit filters for all live. Server, not client, applies eligibility. Market
groups are versioned explicitly configured from S10 type/template/period/
participant/specifier and S13 main pointer (e.g. full-game moneyline, spread,
total). Alternate lines separate market IDs; main pointer never identifies
profile. Game/period/time-window conditions vs player-stat/participant
conditions based on explicit typed mapping. Unsupported group/evaluator
refused rather than guess from names. All price fields reflect only
published latest coherent snapshot, not arbitrary S12 calculated batch.

As built: `group` defaults to `ALL`; the classifications are `MAIN`, `GAME_PROPS`, `PLAYER_PROPS` and `OTHER`.
`group=DERIVATIVES` is not a classification: it is kept and lists the derived lines of every classification.
They come from the versioned deployment configuration `ebenyra.experience.grouping`, keyed by sport, template,
template revision and period as S14 states them. The classification is independent of the role of a line (owner
instruction of 2026-12-28): a derived line has the group of its template. A market that no entry names is `OTHER` and is counted (`ebenyra.experience.markets.other`). Specifiers are
not part of the key, so one template cannot be split by them. The family, period and participant filters are not built, and the WebSocket channel is not narrowed by group.
A cursor belongs to the group and grouping version that gave it.

### The offer, the event card and the single market (as built)

One shape describes an offer in `/v1/events/{id}/markets`, `/v1/markets/{id}/prices`, the event card and every live
frame (`$defs/Market` and `$defs/EventCard` of [realtime.v1.schema.json](realtime.v1.schema.json)).

- `lineRole` comes from the main-line assignment of the family, never from which lines exist, their prices, their
  generation, their availability or their order:
  - `NOT_APPLICABLE` for a market that the current publication no longer covers;
  - otherwise `PRIMARY` for the market that the assignment of its family names, and `DERIVED` for every other market of
    that family, with `mainMarketId` naming the primary one;
  - otherwise `DERIVED` for a price that names a main line, and `NOT_APPLICABLE` for anything else: a market without a
    line, or a line that no assignment covers.
- The assignment belongs to S13. It states it in the request that publishes the prices: the target of a move, else the
  line its pointer names, else, for a configured family, the line the odds are stated for, which the successful
  publication records as revision 1. S14 keeps it in the transaction of the offers, refuses an earlier revision
  (`STALE_MAIN_LINE`) or a second main line of one revision (`MAIN_LINE_CONFLICT`), and states it as `MainLineAssigned`
  and in its snapshot. Only S13 may state main lines (`main-lines:write`), and each member is a market of the published
  event (at most 500 known per family). A refused publication changes nothing; taking offers down changes nothing.
- A market is no longer covered when S14 states it as superseded, or when it is not open and names another calculation
  than the open offers of the profile. Known limit: while nothing of an event is open, a line left behind earlier reads
  `DERIVED` of the current primary again. The assignment and the offers are separate facts, so for a moment a reader can
  see the new assignment before the new prices.
- `locked` and `availability` (`OPEN`, `SUSPENDED`, `CLOSED`; never `OPEN` while locked) say whether it is on offer.
  `freshness` is `CURRENT` only for a price on offer: one that is not open, expired, belongs to another board revision
  or to a view between two calculations is `STALE`, whoever or whatever took it down. A view being rebuilt is not read
  at all (`503 PROJECTION_REBUILDING`). The `freshness` of a list or card is that of the event's authority: an event
  without current authority is not shown.
- Event cards (`/v1/events`, `/v1/events/{id}`, and `event` of a `DELTA`) carry `mainMarkets`: up to 8 offers of the
  book's `MAIN` profile classified `MAIN`, without derived and withdrawn lines, with at most 32 selections together, and
  `moreMainMarkets` when some are left out; a market of more selections is read from the markets of the event. One page costs a fixed number of reads of the projection and no call to an owner.
- `GET /v1/markets/{id}/prices` answers `eventId`, `boardRevision`, `data` (the offer), `streamCursor`, `asOf` and
  `freshness`. A market that the book's `MAIN` profile does not offer, or of an event that may not be shown, is unknown.
- One `DELTA` names at most 50 events; the rest follow in the next. In an `event.markets` frame, `markets` is read after
  `event`, so where the two differ, `markets` is the newer.

Read response: data, nextCursor, scoped streamCursor, projectionGeneration,
asOf, freshness (CURRENT/STALE/REBUILDING or equivalent), query metadata.
EventCard includes eventId, sportingStatus, scheduledStart, sport/
competition/season IDs, participant labels, board status and revision,
main line references, market summaries. No score/status clock, actual event
stats, result, betting ability claim or internal audit. Each offer includes
selection ID/label, odds format, exact value (rational or canonical decimal
display), availability/locked, priceVersion, publicationVersion, validUntil.
No private probability inputs, operator reason strings or provider credential.
Use bounded indexes, stable unique key (scheduledStart,eventId); for stable
multi-page snapshots either materialized version-bounded pagination or
explicit generation/watermark-bound cursor with stale-cursor rejection/restart.
No offset pagination or inconsistency hidden as snapshot. Limits and
projection data derived from approved scopes. Document query plans for actual
compound filters and prove no N+1 owner calls per list.

## Actual WebSocket protocol

Primary browser transport per approved gateway direction. Use one connection
with independent subscriptions; example endpoint /v1/realtime, versioned
subprotocol. Authenticated handshake via secure same-origin session or
short-lived single-use ticket, no long-lived bearer in query. Use existing
sandbox auth and audited synthetic ticket/session enforcement; no production
IdP introduced. Validate Origin, audience, expiry, session status, scope and
entitlement on subscribe/replay and periodically; close or revoke channels
on auth expiry/logout/role/tenant change. Enforce quotas for connections,
subscriptions, frames, outbound queue, replay, rate and heartbeat; require
max/deadline with tests. TLS/WSS in production intent (not approved for
deployment); internal isolated sandbox per existing transport policy.
No arbitrary topics/broker exposure or authoritative commands over WS.

As built: a `DELTA` of `event.markets` carries, for the watched event while it is shown, `markets`: the same page as
`GET /v1/events/{id}/markets` gives a player of the book (up to 100 markets; `nextCursor` says that there are more),
read after the change. When it cannot be read, the client is told `STALE`, the position is kept and it is asked again.
The other player channels carry the event card with its main markets.

| Channel | Subscription filter |
| --- | --- |
| sports.navigation | tenant/book/profile only; independent of league selected in UI |
| events.board | scope + view, sport/competition/season/date filters |
| event.markets | scope + authorized visible eventId, optional market group |
| trading.odds-ticker | staff-specific scope/permissions and bounded event/market filters |

Example subscribe frame (IDs illustrative):
```json
{
  "type": "SUBSCRIBE",
  "requestId": "sub-nav-1",
  "channel": "sports.navigation",
  "scope": {"tenantId":"tenant-id","bookId":"book-id","profileId":"MAIN"},
  "afterCursor": "opaque-scope-generation-sequence"
}
```

Versioned server frames: SUBSCRIBED, SNAPSHOT (or snapshot reference),
DELTA, INVALIDATED, STALE, RESNAPSHOT_REQUIRED, ERROR, HEARTBEAT.
Envelope includes schemaVersion, channel, request/subscription ID,
scope (authorized, server-resolved), eventId (deterministic fact/delta ID),
aggregateId/version, stream cursor, projectionGeneration, occurredAt/asOf,
correlationId, payload. Player payload is allowlisted display view;
staff ticker is separate, includes authorized actor reference/reason,
old/new prices, source/version and instruction status, never secrets/PII
unrelated to role. No score/clock/results on any player channel.
Provide actual JSON Schema/AsyncAPI or equivalent machine-testable contract.

S35 transactionally maintains scoped projection and ordered replay log
(with independent scope/stream sequence), not aggregate revision as cursor.
A filtered channel must not cause false gaps due to unrelated messages:
use one scoped stream with explicit cursor advancement/watermarks for
nonmatching deltas (safe no-op without leaking contents), or per-filter
subscription sequence protocol with proven gap detection. Cursor binds
scope, authorization, generation and channel/filter as appropriate;
tampered/foreign/expired cursor rejected. Snapshot and cursor read from the
same consistent database transaction. On subscription, capture replay high
watermark and catch up from snapshot cursor, install live tail without gap
by replayable log and monotonic checkpoint; no race between subscribe and
snapshot or replay -> live. Use durable S35 replay; gateway has transient
connection state only. Bounded replay retention/time and range, stale cursor
requires new snapshot; duplicate event/cursor ignored, unexpected
gap/out-of-order triggers stale lock and replay/resnapshot. On reconnect
use bounded exponential backoff/jitter guidance, heartbeat, resume from
last applied cursor. Slow consumer disconnect/resnapshot never silently
discard correctness-critical invalidation. Stale/expired/connection lost:
client contract locks prices until proved current. No frontend changes;
test with real authenticated WS client across separate processes.

OFF_BOARD invalidation reconciles board removal and existing detail watch.
Allow terminal/off-board lock update only to connection already authorized
for that event; no fresh off-board subscription by guessing ID. Watch can
receive eligible re-onboard when still authorized, with new snapshot/version;
revoked watch closed. All scopes independent; navigation is not constrained by
board filter. Use actual event-to-projection-to-WS tests with scenario A08/A09,
and scoped multi-client tests A10/A11.
