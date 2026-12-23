# Sports, events and markets: operation and handoff

S06 sports-catalog, S07 event-lifecycle and S10 market-catalog, as built by Spec 010. Synthetic and local only: no
production, availability or regulatory claim.

## Run and verify

- `sh scripts/check-local.sh`: build, static analysis, architecture and real-PostgreSQL tests (`tests/catalog-e2e`).
- `sh scripts/check-images.sh`: images, sandbox boot, `scripts/catalog-smoke.sh` (manual workflow, network isolation,
  restore of each database), SIGTERM, scan and SBOM.

The three services share one PostgreSQL cluster of their own, `catalog-postgres`, with one database and separate
owner, app, backup and read-only roles each. No financial or control service joins its network.

| Service | Database | Reads | Permissions |
| --- | --- | --- | --- |
| sports-catalog | `db_sports_catalog` | none | `catalog:read`, `catalog:write` |
| event-lifecycle | `db_event_lifecycle` | sports-catalog | `events:read`, `events:write` |
| market-catalog | `db_market_catalog` | sports-catalog, event-lifecycle | `markets:read`, `markets:write` |

A service reads another with its own read-only credential (`EBENYRA_CATALOG_URL`/`_TOKEN`, `EBENYRA_EVENTS_URL`/`_TOKEN`).
Outside a sandbox the services need TLS (`server.ssl.*`); they refuse to start without it.

## When something fails

| Symptom | Meaning | Action |
| --- | --- | --- |
| `503 CATALOG_UNAVAILABLE` or `EVENTS_UNAVAILABLE` | the owner gave no usable answer; nothing was written | restore the owner; repeat with the same idempotency key |
| `503` on a command without that code | database lock or statement timeout; nothing was written | repeat with the same key |
| `409 STALE_REVISION` | the resource moved on | read it again and decide again with a new key |
| `409 IDEMPOTENCY_CONFLICT` | the key was used for another command | use a new key for a new command |

The answer of a completed command is stored with it, so a repeat after a lost response is safe.

## Backup and restore

Each database is dumped and restored on its own (`pg_dump` as `<name>_backup`); database privileges are re-applied
by the procedure, as `scripts/catalog-smoke.sh` does. There is no consistency across the three databases: after
restoring one to an earlier point, a market or fixture can name a revision that another database no longer has, and
only new commands notice it. These databases are not part of the coordinated financial backup set.

## Accepted limits

The limits of each API are in its contract. Across services: a reference read before a write can change before the
commit; the write keeps the revision it checked. Nothing may be offered or wagered on these definitions until that
race is addressed.

## Handoff to later work (design only, nothing built)

S07 provides persisted, versioned fixture snapshots, internal filters and one durable fact per accepted transition
(`outbox_event`, never published). Internal filters are not a visibility policy.

- RT-01: S07 owns sporting status. S14 will own book-scoped offer, suspension and freshness. S35 will build scoped,
  eventually consistent navigation and boards; a sport is live when distinct visible fixtures are, never by changing
  the sport. A failed or stale projection is not zero.
- RT-02: a later public board contract offers all, live and upcoming views narrowed by sport or competition, with the
  book taken from authentication.
- RT-03: S07 outbox to an approved broker, to S35 projections, to a WebSocket gateway, with separate subscriptions for
  navigation and board (`docs/delivery/gateway-realtime.md`).
- RT-04: snapshot plus cursor, bounded replay or resnapshot, deduplication by event identity, version-aware ordering,
  stale display, per-subscription authorization and slow-consumer recovery.
- RT-05: the end-to-end Argentina vs Germany scenario of `specs/010-sports-events-markets/spec.md` is a later
  acceptance test. Spec 010 proves only its S07 part.

RB-7 (`docs/delivery/release-blockers.md`) stays open: it must be resolved and tested before the first real publisher
or consumer. No later spec is numbered or approved by this document.
