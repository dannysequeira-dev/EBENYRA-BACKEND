# Staff odds ticker

Status: design, GO in architecture review (design only; code and session changes still need review). Owner decision of 2026-12-28 (`../spec.md`): bounded authenticated
polling and WebSocket delivery, staff only, no new Kafka publisher, no upstream polling per client.

## Ownership

S35 owns the ticker as one more stored view. S13 and S14 keep their records; S35 keeps what it was told. Actor and
reason are kept in ticker tables that no player query reads.

| Entry | Source | Says |
| --- | --- | --- |
| INSTRUCTION | S13 feed | an instruction was received, is awaiting publication, or was refused or failed, with its code |
| CALCULATED | S13 feed | new odds and points were calculated; nothing is on offer because of this entry |
| PUBLISHED | S14 fact applied by S35 | what is on offer changed |
| ATTRIBUTION | S35 | who caused an earlier PUBLISHED entry, learned after it |
| GAP | S35 | history is missing here (rebuild, restore or blocked view) |

From S13, `RECEIVED`, `REJECTED` and `FAILED` produce INSTRUCTION; `CALCULATED` and `PUBLICATION_PENDING` produce
CALCULATED with the new odds; `APPLIED` produces nothing, because PUBLISHED says it. The keys already taken
(instruction and state) and the link from generation to instruction are kept apart from the retained entries, so
pruning brings back no duplicate and loses no attribution.

Entries are never changed. An entry carries what applies of: market, event (null until an instruction that names none
is calculated; the event filter then does not match it), profile, old and new points, old and new odds, offered state,
source and strategy, actor, reason, cause, instruction and generation identifiers, owner time or, where the owner sends
none, S35's receipt time labelled as such.

## Published entries

- Written only while a fact is applied, never from a snapshot or a rebuild, and only when odds, line or state changed.
  Old values are the ticker's own last published ones. After a rebuild or restore they are reseeded without entries,
  a GAP entry is added and a new epoch begins.
- Only a fact with a new price version is attributed: to the instruction with its generation. Any other change shows the
  fact's `cause` and no actor.
- If the instruction is not known yet, an ATTRIBUTION entry is appended when it arrives. Both writers take the same
  per-scope lock, so neither misses the other.
- A main-line move takes old points and odds from the market the move left (`move.fromMarketId` in the S13 feed).

## S13

A calculated price records the event, line and selections (key, American, decimal); older rows show "not recorded".
`trading_transition` gets an identity sequence and index. `GET /internal/v1/trading/ticker-feed?tenantId&bookId&since&after&limit`
requires `trading:read` and returns transitions recorded at or after `since` in sequence order, at most 200 a page.
S35 has its own S13 caller with that permission only. One poller per projected scope re-reads by time from before its
position, by more than the 5 s transaction timeout plus a margin, pages through all of it and ignores what it holds by
instruction and state. It reads outside its transaction and commits entries and position together. A restored S13
whose sequences restart is read again by time; repeats are ignored the same way.

## Sessions

- A session records an audience, taken from the route, never from the body; existing sessions are PLAYER.
  `/staff/v1/realtime/sessions` and its revocation require `trading:ticker`, which S35 checks at open, redeem and every
  use. Redemption tells the gateway the audience.
- A STAFF session may subscribe to `trading.odds-ticker` only, a PLAYER session never to it.
- `GET /staff/v1/trading/ticker` returns the newest entries, the cursor to subscribe from, whether S14 facts are being
  consumed and when S13 was last read successfully, so that silence is not mistaken for calm.

## Reading and replay

One S35 call per scope and cycle, `POST /internal/v1/realtime/ticker-reads`, takes the gateway's staff session ids of
that scope and a cursor, and requires `ticker:read`. In one snapshot it answers which sessions are live and, only if
one is, the entries after the cursor. If it fails, clients are told STALE and given nothing. S35 decides about cursors:
it keeps 10 000 entries per book, and only a wrong epoch or a cursor older than retention needs a new snapshot. The
cursor is bound to scope, epoch and the ticker stream, not to the session. The gateway keeps the newest entries as a
cache only: a cursor ahead of it waits, one behind it is read from S35 in bounded pages, shared between equal cursors
and limited per cycle, with the same `ticker-reads` call and therefore the same session check.

The ticker has its own server frame in `realtime.v1.schema.json` and optional event, market and profile filters.
Part of each book's connection limit is reserved for staff.

## Not included

No player-visible field, credential, token or personal data beyond the staff actor reference. No command over the
socket. No history search: S13 history answers that.

## Tests

A late-committing transition and an overlap above 200 rows lose nothing. Fact first and instruction first end with the
same attribution; expiry or another trader's hold never names the original actor. Player and staff sessions cannot use
each other's channels. Revocation, rotation and loss of `trading:ticker` stop entries within a cycle; an S35 failure
sends nothing. Calls to S13 and S35 do not grow with the number of clients. Gateway restart, a cursor ahead of the
cache, an expired cursor and a rebuild cause no loop, silent gap or false publication. Two S35 instances write no
duplicate.
