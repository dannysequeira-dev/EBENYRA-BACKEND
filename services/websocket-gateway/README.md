# WebSocket gateway

Profile: Infrastructure-oriented (ADR-018); no database. Sandbox only.

`/v1/realtime` keeps a connected client informed of its book. It delivers notice of change, never proof of anything:
reads over HTTP stay authoritative, and no command is accepted over the connection.

Connecting. The client opens a session over HTTP (`POST /player/v1/realtime/sessions` through the API gateway) and
offers the subprotocols `ebenyra.realtime.v1` and `ticket.<ticket>`, with an allowed `Origin`. The ticket is used once.
This path alone is authenticated by ticket instead of bearer token.

Subscribing. The client reads its view over HTTP and sends `SUBSCRIBE` with `requestId`, `channel`
(`sports.navigation`, `events.board`, `event.markets`), `scope` (tenant, book, optionally `"profileId":"MAIN"`), an
optional `filter` (`view`, `sportId`, `competitionId`, `seasonId`; `eventId` for markets) and `afterCursor`, the
`streamCursor` of that read. Tenant and book must be those of the session.

The messages are published in `specs/011-odds-pricing-realtime/contracts/realtime.v1.schema.json`.

Server frames: `SUBSCRIBED`, `DELTA` (applies on `previousCursor`; a change with a null event means the event is not in
the view: drop it or read again), `RESNAPSHOT_REQUIRED`, `UNSUBSCRIBED`, `ERROR`, `STALE` (lock prices until a delta),
`HEARTBEAT`. After `STALE` each subscription stays locked until its own `DELTA`, and a client that hears nothing for 30 seconds
locks all of them. Close codes: 4401 the session ended (expired, revoked or its credential changed), 4400 protocol violation,
4429 too many connections, 4408 no subscription for 15 seconds.

Bounds: 500 connections, 200 of one book, 8 subscriptions, 4 KiB frames, 10 messages a second, a 512 KiB send buffer;
all held in memory per instance. Delivery polls S35 once a second, with at most 8 reads at once. A handshake reaches S35 only within 4 at once and
20 a second, so a flood of bad handshakes can also keep good ones waiting.

Not for production: no TLS in the sandbox, sessions stand for workload credentials and not for people, polling rather
than push, limits not shared between instances.
