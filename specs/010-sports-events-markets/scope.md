# Spec 010 — Sports, Events and Markets: scope

Status: **approved by the owner** (launch message of this execution, received 2026-12-23): "I, Danny Sequeira, have
reviewed and explicitly approve the scope, decisions D010-1 through D010-12, specification, plan and tasks in
`specs/010-sports-events-markets/` (revision 2, Live Now foundation)." Local execution through C5 and local commits
only; no publication or merge. Development/synthetic only.
Revision 2 (2026-12-23): Live Now query contracts and durable lifecycle facts.

## Objective

Materialize the canonical sports model and manual event/market definition workflow,
without introducing prices, bets or financial effects. Provide the authoritative
status queries and durable change facts needed by future live navigation and
Live Now boards. This is the catalog portion
of the previously proposed F1 slice (003), not completion of F1.

Baseline: main after merged PR #10, `cc8d6dd8e21f5b00eb3a3028b8e631b2a92099ba`.
The squash message records both checked gates passing for the PR head
`096b5b00d959934865d3154bbfe3fc0fda7a054e`, tree
`b31e726e457a0ec5ca4c44fb1f33baad87779682`. Verify locally; these are reported
gate results, not independent review or release approval. The remote squash
commit tree has already been verified to match the checked tree. Reconcile stale handoffs
using evidence, not by restarting previously completed recovery work.

## Authorized slice

| Checkpoint | Service | Authority | Architecture and persistence |
| --- | --- | --- | --- |
| C0 | Baseline | Existing governance | Read-only verification, evidence and precise plan |
| C1 | S06 sports-catalog | D06 | Light DDD/hexagonal, ORM-first hybrid |
| C2 | S07 event-lifecycle | D07, D10 | Rich modular DDD/hexagonal, JdbcClient; live queries and durable lifecycle facts |
| C3 | S10 market-catalog | D11 | Rich modular DDD/hexagonal, ORM-first hybrid |
| C4 | S06/S07/S10 integration | D06, D07, D10, D11 | Typed event/statistic concepts, props and alternate lines |
| C5 | Delivery | All three new services | Independent reviews and local/image gates |

## Decisions submitted for explicit owner acceptance

- D010-1: Three existing service cards, not a new monolith or a new fourth service.
  Implement the approved registry profiles; no architecture or runtime replacement.
- D010-2: `Event` is the canonical sporting fixture (the business term "game").
  A sport's event types and statistics describe possible game occurrences; S09
  official-results will own observed occurrences and confirmed result facts. No
  observed game timeline or score is invented in these three services.
- D010-3: One canonical market type may be used by multiple sports through
  versioned sport-specific templates. Concrete markets belong to an event;
  alternate lines, period markets and team/player props use the same identity
  model. Structural readiness is not availability or approval to wager.
- D010-4: Synthetic, operator-controlled, tenant-scoped canonical catalogs;
  no book-specific duplication of price-independent facts within that tenant.
  Require explicit tenant and authorized book/service context using existing
  security; no cross-tenant access, global public catalog, tenant/book management
  or final ADR-008 B2B policy. If existing auth cannot enforce this narrow model,
  stop the affected slice rather than relax it.
- D010-5: Manual sourcing only; exact versioned definitions and typed specifiers,
  stable IDs, explicit revision/archival policy, no implicit merges or hard delete.
  Settlement rule references are symbolic versioned contracts, not approved
  rule implementations. No house rules inferred from examples.
- D010-6: New private databases and their initial Flyway migrations only;
  keep the existing financial database set, admission/fence policy, recovery
  code, security contracts and approved versions intact. No alteration of
  existing financial schema. Extend gates to cover new services, never reduce them.
- D010-7: Local durable domain facts are recorded atomically with deterministic
  identity as required by the service contracts. S07 fixture creation and
  lifecycle/schedule changes MUST write their durable outbox facts. No real
  publisher, consumer, broker or event relay in
  this scope; RB-7 stays open. Cross-service authoritative reads use the existing
  internal authenticated HTTP patterns, not shared data access.
- D010-8: Accept the owner's merged epoch-binding slice as the intended
  predecessor, subject to C0 verification and independent architecture/security/
  recovery review. Spec 009 items 3, 4 and 6 remain registered and deferred.
  Missing evidence must be reported honestly; a real blocker stops new work.
- D010-9: Autonomous local execution through C5, including local commits and
  evidence updates, only after explicit approval of these documents. No push,
  PR creation, merge, deployment, tag, release or approval of subsequent specs.
- D010-10: S07 owns sporting status, not prices, market availability or user
  navigation. Support authorized, server-side all-status/live/upcoming queries
  across competitions or narrowed by sport, competition and season; retain
  raw status filters and optional date bounds. For this slice LIVE means
  IN_PROGRESS; SUSPENDED is a distinct sporting pause, not market suspension.
  Do not infer live from scheduled time or a count of open markets.
- D010-11: S14 market-publication will own book-specific availability; S35
  experience-query will own the player-facing event board and navigation read
  models (including per-sport distinct live fixture counts and ordering).
  A navigation subscription must be independent of the board's selected league.
  Use scoped visible events, not raw canonical counts, for player navigation.
  No S14/S35 implementation, public read API, persisted Sport.isLive or
  sidebar-specific logic in Spec 010.
- D010-12: WebSocket is the existing primary browser transport per
  `docs/delivery/gateway-realtime.md`; SSE is only a separately justified
  fallback. Design facts and snapshots for future version-aware replay, without
  introducing a broker, real consumer, gateway, cursor service or browser
  transport now. RB-7 is mandatory before the first real publisher or consumer.
  Snapshot/cursor consistency, reconnect, gap recovery and scoped subscriptions
  belong to the later projection/gateway slice.

## Exclusions

No S08 feed adapter, S09 official results, S11 probability model, S12 pricing
engine or other new service.
No odds, price values, implied probability, margin, derivative calculations,
correlation pricing, bet products, quote, betslip, acceptance, exposure, settlement,
cashout, market publication, provider mapping/integration, frontends or public APIs.
No S35 read-model materialization, live-menu projection, WebSocket/SSE server,
broker, event relay, consumer, WS subscriptions or client code.
No production/real-money, G3/G6, external keys, source control automation or
unapproved dependencies/ADRs. Do not turn proposed wider F1 tasks into work here.

## Completion

A synthetic operator can create and query a sport, its definitions, participants
and fixture, then define and query valid concrete markets and selections for it.
A second synthetic sport proves the model is not football-specific; the acceptance
matrix adds further sport fixtures. A fixture can go live, appear in global or
filtered internal queries and leave the live result set when it ends or is
sportingly suspended; the exact lifecycle facts survive retries and restore.
Authorization, identity, revisions,
concurrency, failure behavior and private-db restoration are evidenced. Both gates
pass on the final clean local HEAD; the owner decides publication and merge.
