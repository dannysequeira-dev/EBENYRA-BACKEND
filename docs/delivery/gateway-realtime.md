# API Gateway and WebSocket Gateway
Status: mandatory owner scope; exact runtime, topology, versions and quotas proposed for ADR approval.

## HTTP ingress
API Gateway is a backend ingress boundary distinct from frontend BFFs. Route namespaces separate player, staff and partner/integration APIs (actual paths to be approved). TLS, WAF/rate limits, request limits, route allowlists, correlation, deadlines, API version and safe errors. Validate token issuer/audience/signature/expiry, machine credential and tenant/book scope; service owners reauthorize every command/query. Strip untrusted forwarded tenant/identity headers; propagate verified context with authenticated service identity. Internal services/brokers/DBs not public. Separate staff/player/integration audiences and resource pools; gateway does not own balances, business policy or canonical writes. No gateway retry for ambiguous money without stable idempotency/status. Fail closed when mandatory auth unavailable.

## WebSocket transport (required)
WebSocket is the primary browser live-update transport, superseding earlier SSE-vs-WS undecided direction; SSE optional only as separately justified fallback. Use WSS, authenticated handshake with same-origin secure session or short-lived single-use WS ticket (avoid long-lived query bearer), validate Origin and scope; revoke or close on logout, credential/role/tenant changes and expiry. Reauthorize each subscription, prohibit arbitrary cross-book topics, connection/subscription/message quotas, heartbeat and bounded exponential backoff with jitter. WebSocket Gateway is stateless except transient connection subscriptions; durable facts remain in owning services and scoped replayable read models. Internal broker never exposed. One connection per app/session where appropriate; do not make other product startup depend on it. No financial commands over WebSocket by default; HTTP authoritative mutations and status lookup.

| Channel | Producer / projection | Scope |
|---|---|---|
| sports.market / event | S07/S14/S35 | entitled book/public market policy |
| player.wager | S17/S22 | own player/book |
| player.wallet / cashier | S24/S25/S26 | own player/book; status only |
| staff.wagers | S17/S19/S22 via S33 | authorized tenant/book/agent/player scopes |
| staff.transactions | S25/S26/S30/S29 via S33 | authorized financial scopes |
| staff.risk / operations | S19/S32/S33 | authorized staff scopes |

Envelope: channel, eventId, schemaVersion, scope, aggregateId/version, stream sequence/cursor, occurredAt/asOf, correlationId, payload. Define snapshot+cursor with no-gap replay; buffer during snapshot, dedupe event ID, detect missing/out-of-order cursor, request replay/resnapshot, show stale until recovered. Bounded queues, coalesce read-only market updates only when correctness preserved, never silently drop terminal financial status; disconnect/resnapshot slow consumers. Do not broadcast PII/secrets or another player's balances. Server push is notification/projection, never proof of money finality; status lookup remains authoritative. Track connection counts, lag, gaps, replay failures, auth denies, queue depth, dropped/coalesced read updates and correlation in Grafana.

## Backoffice tickers
Wager Ticker: incoming, delayed, pending, accepted, denied, recovery, settled/corrected; ticket/operation reference, timestamp, book, permitted player reference, product, stake/currency, odds and status, reason/assigned review when authorized. Transaction Ticker: reserves, releases, deposits, withdrawals, wager/casino settlements, reversals, unknown and reconciled states; operation ID, provider/integration reference, amount/currency, product, permitted player ref, status and timestamps. Separate tabs/streams and scopes, filters by book/player/status/type/date, server pagination, snapshot/replay and optional alert counters. No client optimistic acceptance; review/action is authorized versioned HTTP command to owner with reason/audit and approval when required. Never expose credentials or complete payment details. 
Acceptance: unauthorized upgrade/subscription, revoked sessions, duplicate/reordered/gap events, reconnect, slow clients, high traffic, gateway/node failure and tenant leakage; test independent HTTP status during WS outage, authoritative guard safety, and global/per-service Grafana.
