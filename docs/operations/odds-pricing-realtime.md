# Operating sandbox odds, pricing and publication

Scope: the development sandbox of Spec 011. Nothing here is a production procedure or an approval of real exposure.
The broker has its own page, [facts-transport.md](facts-transport.md).

## Services and order

Start with `docker compose -f deploy/compose.sandbox.yaml up`. When services are updated one at a time, update the
event owner, then pricing, then publication: each later one refuses what an earlier old one cannot state. Offers
published before derived prices named their main line carry no main; let them expire or publish them again before a
family is configured on their event.

The tokens in the sandbox files are synthetic and public. Never reuse them.

## Alternate lines of a family

A trader states the main line and its odds. EBENYRA makes and prices the alternates; nobody supplies them.

- Configure: `POST /internal/v1/trading/derivative-families` with the profile, a market of the family, lines above and
  below, increment, optional lowest and highest line, and the model. Each change is a new version; a stale version is
  refused. Disabling takes the alternates down and keeps their history. The takedown is made by recalculation, which does
  nothing while a market of the family is locked, after the main price has lapsed or after a policy change: alternates
  then stay until they expire. When they must come down now, suspend them.
- Pricing needs an approved model version that covers the fixture's **current** revision. Every fixture status change,
  including going live, needs a new model version. Without one the main line stands alone.
- A line the model cannot support is refused by itself and is not offered. The pricing generation names the reason.
- Suspending or losing the main line takes its alternates down. A suspended alternate blocks publishing its main line.

## Recalculation

Families are calculated again when the pricing policy, the covering model version or the family configuration changes.
It starts only from prices that are published and unexpired, under the authority of the configuration's author. It never
states a typed or provider price again: under a new policy those lapse, and a trader states them.

If publication refuses after pricing (for example the board moved), the offers of the event stay down until a trader or
a new provider quote states the price. Manual prices expire after the policy's maximum age; recalculation keeps that
expiry and renews nothing.

Alerts: `TradingLineOutOfBounds` and `TradingRecalculationRefused`.

## Following a provider

- Map the feed: `POST /internal/v1/feed/mappings`. Set `followsLine` when the provider's main line moves; the mapped
  market is then the anchor, and messages use schema version 2 with `mainLine`.
- Follow: `POST /internal/v1/trading/follow-rules`. A followed line needs `bounds` (`lowest`, `highest`,
  `largestStep`). There is no default. Set them per market: they are the protection against a wrong line in a feed.
- A sandbox provider can also be pulled (`EBENYRA_FEED_PULL_ENABLED`), with server-sent events or, with
  `EBENYRA_FEED_PULL_PROTOCOL=WEBSOCKET`, a WebSocket that is subscribed after the last accepted cursor.
- The line's sign follows the anchor market's convention. Tell the provider.
- `GET` of the rule shows the recent skips.

| Skip | Meaning | Action |
|---|---|---|
| `LINE_OUT_OF_BOUNDS` | The provider's line is outside the rule. The old main line stays on offer until it expires. | If the provider is right, follow *Moving a line the rule refused* below, or change the rule. |
| `LOCKED` | A trader lock holds a market of the rule. | Unlock when ready; only data seen after the unlock is used. |
| `MARKET_CHANGED` | A named market has another revision. | Save the rule and mapping again. |
| `LINE_UNAVAILABLE` | No market of that line could be made or used. | Read the trading service's log. |

A rule saved before bounds existed follows nothing until it is saved again.

### Moving a line the rule refused

1. Lock the rule's anchor market. An active rule otherwise replaces a price typed by hand with the next newer quote.
2. If the old line must come down at once, suspend it (below), and lift that suspension again before step 3: a
   generation that holds a suspended line is refused whole (`TRADING_SUSPENDED`). Lifting reopens nothing.
3. Move the main line by hand, naming the old line in `withdrawnMarketIds` so that it is not priced again as an
   alternate.
4. Change the rule's bounds if needed, then unlock. Following also resumes by itself when a lock expires.

## Suspending, lifting and resuming

There are two separate holds.

| Hold | Command | What it does | How it ends |
|---|---|---|---|
| Trading suspension | `POST /staff/v1/trading/suspensions` with `profileId`, `marketId`, `suspended`, `expectedVersion`, `reason` | Takes the offer down and refuses every publication that holds the market. | State `suspended: false`. It reopens nothing: publish a price again. `RESUME` does not work on it. |
| Offer suspension | `POST /staff/v1/offers/{marketId}` with `action` `SUSPEND` | Holds the offer: later prices are published still suspended. | `action` `RESUME`. |

`action` `CLOSE` on the same route is **final**: the offer cannot be resumed, and every later generation that holds the
market is refused whole (`MARKET_CLOSED`), so leave it out.

A trading suspension does not check that the market and profile exist: confirm with `GET /staff/v1/offers/{marketId}`.
Who suspended and why is in the fact that was sent, not in the instruction history. A suspended alternate also stops
every later price and followed quote whose generation holds that line, so the event's prices lapse.

## Taking an event off the board

`OFF_BOARD` needs no other owner and locks the offers at once. Back `ON_BOARD`, nothing reopens by itself: publish the
markets of a profile again in one calculation: a separate publication suspends the others.

## A degraded provider

`GET /internal/v1/feed/providers/{providerId}/streams/{streamId}` (staff, `feed:read`; the provider's own read is
`GET /v1/partner/odds/streams/{streamId}`) shows `gap`, `idle` and `lastAcceptedAt`. A gap ends when
the missing sequences arrive or the provider sends a full snapshot. `FEED_DEGRADED` takes down every price of the
**book** that rests on a quote made before it, whichever stream it came from; typed prices stay.

## Locks

`POST /internal/v1/trading/locks` with `locked`, `durationSeconds`, `expectedRevision` and a reason; the actor is that of
the credential. A lock stops following and recalculation for the
markets it names, also for one already under way. It never holds back a safety takedown.

## Pricing profiles

A profile is registered before anything is priced under it: `POST /staff/v1/trading/line-profiles` with `profileId`,
`kind` (`MAIN` or `ALTERNATE`), `name`, `active`, `expectedVersion` and `reason`. A book has one `MAIN` profile, which
is not retired; register it with the identifier that the board query service shows players
(`EBENYRA_PROJECTION_MAIN_PROFILES`). Nothing checks that the two agree. Retiring an alternate profile refuses new
instructions, families and follow rules under it. It withdraws nothing: suspend or lock what it has on offer.

## Staff odds ticker

The board query service reads trading once per book and second with its own read-only credential
(`EBENYRA_TRADING_FEED_URL`, `EBENYRA_TRADING_FEED_TOKEN`) and keeps the newest 10 000 entries per book. Staff open a
session with `POST /staff/v1/realtime/sessions` (permission `trading:ticker`), read
`GET /staff/v1/trading/ticker` and subscribe to `trading.odds-ticker` from its cursor. `publishedFollowed: false` or an
old `tradingReadAt` means that silence says nothing. A rebuild of the view adds a `GAP` entry and asks subscribers to
read again. After a restore of `db_experience_query`, ask for a rebuild.

## Known limits

- No metric counts alternates that pricing refused; the pricing generation names them.
- A line that returns while it still has an earlier price is held to that price's move limit, even when it has lapsed.
- A followed book's derived and carried prices are not copied; the follower needs its own family.

## Retiring a feed mapping

Stop the partner from sending the market first, suspend what is still on offer, then retire the mapping (post
its next version to `/internal/v1/feed/mappings` with `retired: true`), then have the partner send a snapshot without
it. A push for a retired market is refused as unmapped, which marks the stream's gap and takes down the reference prices of the whole book quoted before it. Retiring states no fact: an offer priced from the retired quote stays until it expires or a trader takes
it down. Afterwards read the stream's health.

## Facts marked as unsent

The four fact publishers send what `outbox_pending` marks. Only the database triggers write it. The drill
`scripts/check-facts-drill.sh` compares the markers with the delivery records; `ebenyra.facts.unsent` counts markers and
would not notice one that was removed by hand.

## Upgrading and rolling back

Rows written by this version name fields that earlier builds do not know (a market's sport in a publication, `retired`
in a feed mapping). An earlier build of the publication or feed service refuses to read them: roll those two back only
onto an empty or reset sandbox database. Upgrade the board query service before the realtime gateway and before the
publication service.

Migration `V16` of the board query service records why an offer is not open. Offers held from before it have no
cause: a withdrawn line among them reads as a current one, and a held offer reads as stale, until the view is rebuilt.
Rebuild the view after this upgrade (`POST /internal/v1/projection/rebuild`).

## Main lines

Migration `V18` of market publication and `V17` of the board query service keep the main line of each family. Upgrade
S35 before S14 sends the new fact, or with it: an S35 without it cannot read `MainLineAssigned`. Upgrade S14 before
S13, which names the main lines in its publication request.

Nothing is filled in from earlier data. A family published before this upgrade has no assignment, so its main line reads
`NOT_APPLICABLE` until S13 publishes the family again (an instruction for its main line, or a move); a rebuild cannot
supply what S14 never received. After an S14 upgrade or restore, publish each family that is on offer again, then rebuild
the view (`POST /internal/v1/projection/rebuild`).

An instruction recorded before the upgrade and still waiting for its publication states no main line.

**After a restore of the trading service** its pointer can be older than what S14 holds. S14 then refuses every
publication of that family as `STALE_MAIN_LINE` or `MAIN_LINE_CONFLICT`: nothing wrong is offered, and the family's
prices lapse. There is no command that realigns the two. Treat it as an incident and do not edit either database by
hand without the owner's decision.

## Market groups

The board query service groups a book's markets for display from `ebenyra.experience.grouping`: a `version` and a list
of `markets`, each with `sport-id`, `template-id`, `template-revision`, `period-code` and `group` (`MAIN`,
`GAME_PROPS`, `PLAYER_PROPS` or `OTHER`). Nothing is built in: until an operator states entries, every
market is `OTHER` and event cards carry no main market. The current main line of a family does not change a market's
group; alternate lines carry the group of their template, have line role `DERIVED` and name their main market. An entry
with `group: DERIVATIVES`, accepted before, now stops the service from starting: classify the template as what it is. Raise `version` with every change. A market named twice or an incomplete
entry stops the service from starting. A new template revision is `OTHER` until it is named, and
`ebenyra.experience.markets.other` counts how often an `OTHER` market is served. Offers published before the publication
service stated the type get their group when they are published again. Upgrade the board query service before the
publication service.

## Publication fence and takedown (Spec 012)

The fence is off until `EBENYRA_FENCE_ENABLED` is set with `EBENYRA_FENCE_BOOKS` (`tenantId/bookId`),
`EBENYRA_TENANCY_URL` and `EBENYRA_TENANCY_TOKEN`, and `EBENYRA_CALLER_MARKET_PUBLICATION_SHA256` with its scopes at
S01. Enable it only after S13 runs a version that handles `409 BOOK_BLOCKED`. `503 FENCE_UNCONFIRMED` means no pull
was answered for 10 s, also just after a start; alert `PublicationFenceNotPulled`. Taking off, suspending, closing and
withdrawing never depend on the fence.

Further conditions before enabling it: a priced instruction that a fence or an outage holds is retried for at most
60 s and is then withdrawn with `AUTHORITY_WAIT` (a person gives it again; automatic work prices anew), so that no
older price is published when the owner returns. An enabled fence without books, or with a book that is also exempt,
does not start.

While identity is down nobody signs in. A book is then taken off with the takedown credential, on the internal network
only: set `EBENYRA_CALLER_TAKEDOWN_SHA256`, one `tenantId/bookId` in `EBENYRA_CALLER_TAKEDOWN_SCOPES` and
`EBENYRA_CALLER_TAKEDOWN_EXPIRES_AT`, record the named holder, and send
`POST /internal/v1/board/takedown` with `tenantId`, `bookId` and `reason`; repeat with `after` set to `next` until it
is empty, and check `GET /internal/v1/board/live`. Every use alerts. Remove the credential afterwards.

## People on S13: cutover and rollback (Spec 012)

A rule or family has a responsible person only through the route of people. Until the window ends, work without one
keeps the check of its configured author (`EBENYRA_AUTHORS_WITHOUT_PERSON`, default `true`).

1. Inventory the active rules and families by author, on the database with the read-only role:

   ```sql
   SELECT 'rule' AS kind, tenant_id, book_id, content->>'actor' AS author, count(*)
     FROM (SELECT DISTINCT ON (tenant_id, book_id, profile_id, event_id) * FROM trading_follow_rule
           ORDER BY tenant_id, book_id, profile_id, event_id, version DESC) r
    WHERE active AND expires_at > now() GROUP BY 1, 2, 3, 4
   UNION ALL
   SELECT 'family', tenant_id, book_id, actor, count(*)
     FROM (SELECT DISTINCT ON (tenant_id, book_id, profile_id, event_id, template_id, period_code, conditions) *
             FROM trading_family_config
           ORDER BY tenant_id, book_id, profile_id, event_id, template_id, period_code, conditions, version DESC) f
    WHERE enabled GROUP BY 1, 2, 3, 4;
   ```

2. Deploy S13 with both callers: the operations credential and the gateway (`EBENYRA_CALLER_EDGE_SHA256`,
   `EBENYRA_IDENTITY_URL`, `EBENYRA_IDENTITY_TOKEN`). Confirm with a synthetic tenant.
3. Add `trading` to `EBENYRA_DELEGATED_GROUPS` of the gateway (with `EBENYRA_TRADING_URL` and `EBENYRA_TRADING_TOKEN`), together with
   the client, away from matches.
4. Traders read `GET /staff/v1/trading/standing-work` and take over what stays, at most 100 items at once.
5. Set `EBENYRA_AUTHORS_WITHOUT_PERSON=false`. What nobody took over stops and is listed as `NEEDS_CONFIRMATION`.
6. Remove the operations entry only when the checkpoint is accepted (not before).

**Rollback** (possible until step 6, with the client, by removing `trading` from `EBENYRA_DELEGATED_GROUPS`). An earlier image would run waiting work again under its old
author. First stop every item of `state=NEEDS_CONFIRMATION` with the stop command of the old caller (`active: false`
on the follow rule, `enabled: false` on the family), then run
`sh scripts/trading-rollback-check.sh tenantId/bookId ...` for every book; roll back only when it ends with 0. Rules
written by people stop on the earlier image because it knows no such author. Columns and tables stay.

**Alert `TradingAutomaticPricingPaused`.** The authority of a responsible person cannot be told for 10 s, so rules and
families wait. Check S02. A priced instruction that waited 60 s is withdrawn; protective commands keep working. Grafana
delivers it to the synthetic `desk-receiver` of the sandbox; a real desk channel is not configured.
