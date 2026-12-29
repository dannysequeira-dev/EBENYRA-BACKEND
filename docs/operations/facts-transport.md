# Operating the sandbox facts transport

Scope: the development sandbox of ADR-028 only. Nothing here is a production procedure.

## Turn it on and off

On: `docker compose -f deploy/compose.sandbox.yaml -f deploy/compose.facts.yaml up`. The override adds the broker,
declares topics and grants once and gives the five client services their logins.

Off: start the services from `compose.sandbox.yaml` alone. Relays and consumers then do not exist; outbox rows and every
synchronous read stay. Prices and board authority still expire. Do not run a relay built before the exclusion record
(ADR-028, rollback).

Invalidation commands (S08, S11, S12, S13 to S14) do not use the broker and stay on.

If the override is removed while the player view is still being rebuilt, nothing is left to finish it and it answers 503
until an operator calls `POST /internal/v1/projection/rebuild` once.

## Alerts

| Alert | Meaning | Action |
|---|---|---|
| FactsStalled | A consumer is not reading | Check the broker, the declared topics, the consumer's database and the owner it recovers from. It continues by itself unless FactsBlocked is also raised. |
| FactsBlocked | A consumer stopped at a record it cannot apply and cannot narrow | Correct the cause, then release. It does not continue by itself. |
| FactsUnsent | A relay cannot send; takedowns of that owner wait for prices to expire | Read the owner's log: broker, login, grant or a refused record. |
| FactsQuarantined | A fact was stored as evidence and blocks an event or a whole consumer | Read `fact_quarantine` in the consumer's database, correct the cause, then release. The alert clears after 15 minutes; an event block does not. |
| InvalidationsUnacknowledged | S14 refused or did not answer an owner | Read the owner's log. Until it clears, suspend affected offers through S14 by hand. |

## Release a blocked consumer

Only after the cause is corrected.

- Publication service: `POST /internal/v1/board/reconcile` with `board:write` for every book that has a board.
- Player view: `POST /internal/v1/projection/rebuild` with `experience:rebuild`.

Both forget the positions, so the consumer records the log end, reads its owner again and continues from there. With
the broker on, the player view answers 503 from the request until its consumer has done so, for as long as the broker or
the publication service cannot be read.

A rebuild of the player view also reads names and event cards again. Events are listed again as their cards arrive,
which takes seconds; `ebenyra_experience_cards_unresolved` shows how many are still missing. The same holds for a live
event after its owner changes it: it is not listed until its card of the new revision is read, and stays unlisted while
event lifecycle cannot be read.

## After a restore of a database

### Publication service (S14): state every invalidation again

A restored S14 has lost the invalidations and holds recorded after its backup, and their owners will not resend what
was acknowledged. Offers that depend on a retired model, a degraded feed, an old policy or a trading hold can be open
again. Before S14 is started on the restored database, connect as database owner to each of `db_probability_model`,
`db_sports_feed_adapter`, `db_pricing_engine` and `db_trading_operations` and run:

    DELETE FROM outbox_invalidation;

Start S14 and wait, before anyone publishes or resumes, until this answers 0 in each of the four databases, with the
owner's type (`ModelVersionRetired`, `FeedDegraded`, `PricingPolicyChanged`, `TradingSuspensionChanged`):

    SELECT count(*) FROM outbox_event o WHERE o.event_type = '<type>'
      AND NOT EXISTS (SELECT 1 FROM outbox_invalidation a WHERE a.event_id = o.event_id);

The gauge `ebenyra_invalidations_unacknowledged` is only a hint: it is set after a pass, and an owner that is down
shows nothing.

Restating everything is safe: an invalidation only takes down, and a hold is kept by its highest version. Until the
four are done, a publication can be accepted that should not be.

Then rebuild the player view and reconcile the board. Facts older than the rebuild are not read again, so none from
before the restore can win. The view can hide an event whose revision S14 now states differently; that fails closed.

Start the rebuild only once the old publication service is stopped and the restored one is serving, so that its pages
come from one history. `scripts/check-facts-drill.sh` drills this. A restore that nobody follows with a rebuild is not
detected: what S35 shows of it is bounded by the board authority.

### Others

| Restored | Then |
|---|---|
| Player view (S35) | Rebuild it. |
| Event, market or price owner (S07, S10, S12) | Reconcile the board. S14 keeps the newest revision it was told and refuses an older one until the owner reaches it again. A reused number with other content is stopped only if S14 received the original as a fact. |
| Event owner or sports catalogue (S07, S06) | After the owner is back, rebuild the player view: a reused revision number may stand for other content, and only a rebuild reads names and event cards again. |
| Trading (S13) | Follow *After a restore of the trading service* below. |
| Feed adapter (S08) | A restore can bring back a retired mapping and an older stream position: retire again, then have each provider send a full snapshot. |
| Broker | Declare the topics and grants again. Consumers see another topic identity and recover from the owners. |

### After a restore of the trading service

The restored service is as it was at the backup: locks, follow rules, family versions and main-line pointers too. A lock
made later is gone and an unexpired rule can follow a market that a trader had locked.

1. Before the restored service starts, take the affected events `OFF_BOARD`: its follow worker polls every 2 seconds and
   can act on a revived rule before anyone stops it. Then stop the rules (`active: false`) and lock again what was locked.
2. Read the holds in the publication database, there is no API for them:
   `SELECT profile_id, market_id, version, suspended FROM trading_suspension WHERE tenant_id = … AND book_id = …`.
3. For **every row**, lifted ones too, state the market again until the version that trading answers is above that
   version, ending in the state the trader wants. A lower version is not kept: the next publication could reopen an offer.
   Restating a lifted market also takes its offer down.
4. Check the family configurations and main lines, activate the rules, put the events back, and then publish again the
   markets that should be on offer.

## Checks

- `sh scripts/check-facts-access.sh`: grants and logins.
- `sh scripts/check-facts-drill.sh <project>`: restarts and a lost log, after `catalog-smoke.sh`.
