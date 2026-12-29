# Spec 011 — execution checklist

All tasks initially unchecked. IDs are stable. Record actual command, exit
code, result, evidence path and commit when checking; never check a task
because a plan or test was merely written. Gate items may remain unchecked
in exact tested commit, with evidence in the final local report.
Development and publication workflow until final delivery: owner decision of 2026-12-26 in [scope](scope.md).

## C0 — baseline, scope, authority
- [x] T001 Verify branch/base, PR #11 gate/tree evidence and clean/prepared tree;
  reconcile Spec 009/010 evidence and unresolved issues. PRE-01.
- [x] T002 Read authorities, source notes, skills, roles, actual code and
  topology; bounded inventory of existing outbox, security and API contracts.
- [x] T003 Independent architect/security recovery review of prerequisites.
  Enumerate RB-7/D3 actual financial and nonfinancial writes and uniqueness,
  identity, legacy facts/inbox; explicit allowed repair vs owner stop. PRE-02.
- [ ] T004 Design broker choice/ADR, DB grants, resource/rollback/restore
  plan, event topology and contracts; record findings and C1 go/no-go.
- [x] T005 Write C0 baseline and progress, record supplied scope approval
  without fabricating evidence. Commit through hooks; stop if blocked.

C0 evidence: [c0-baseline](evidence/c0-baseline.md) (T001 to T003 and T005; limits of T002 stated there). T004 is
open. T102 closed under D011-15: [c1-rb7](evidence/c1-rb7.md#closure-under-d011-15), with its recorded limits.

## C1 — admission to first real messaging
- [x] T101 Add necessary nonfinancial forward migrations/facts, preserve
  legacy IDs/hashes, prove tuple uniqueness including S10 selection subjects.
- [x] T102 Verify D3 and all global RB-7 items with actual evidence; if
  finance change needed, stop before live publishers/consumers. No waiver.
- [ ] T103 Implement generic outbox/inbox/relay mechanics, payload validation,
  dedup and version guards; independent architecture/security recovery review.
- [ ] T104 Only after verified RB-7 closure, accept scoped Kafka KRaft ADR,
  pin image/client, private listener, topology, metrics/quotas, bounded retry;
  actual broker and real transactional integration tests. A12.
- [ ] T105 Establish versioned wire contracts and nonfinancial event
  bootstrap/cutover, negative fixtures, log evidence and coherent commit.

T105 progress: `contracts/facts/catalog-facts.v1.json` states the S06, S07 and S10 facts and their exclusive types,
checked against committed facts by `FactContractIT`. Open: event bootstrap and cutover, contracts of the S08, S11, S12
and S13 facts, and coverage of facts that the test run does not produce.

## C2 — probability and price

- [x] T201 Register S11 profile, JdbcClient DB, model/version/coverage/
  validation/approval/retirement and snapshot contracts, pure math. MOD-01–03.
- [x] T202 Register S12 rich modular profile, domain core/service,
  application/dataaccess/integration/messaging/container, DB and contracts.
- [ ] T203 Exact odds types/conversions, rational, ladder, policy validation,
  post-round constraints, versioned config and limits. PX-01–02; A01–02.
- [ ] T204 Model/ref/manual strategies with full batch, one-side and
  counterpart policies, correct weighted payout and refusal. PX-03; A02–04.
- [ ] T205 Pure evaluator and covered derivatives incl. opposite signed
  spread, totals, 1X2/DNB/DC, push/Asian split, prop contract. PX-04; A03/A07.
- [ ] T206 Versioned price batch and family generation persistence, history,
  idempotency, outbox/receipt, scoped APIs/locks and rejected audit. PX-05.
- [ ] T207 Golden/property/integration tests, actual independent math and
  architecture review, fix/re-review, evidence and coherent commit.

C2 evidence: T201 is commit `fa351cf` (full local gate exit 0: 486 architecture, 438 financial and 60 catalog tests;
`.artifacts/spec011/s11-commit.log`). Limits are in the S11 README. Its independent math and architecture review is
part of T207.

S12 is built (T202; no messaging module before C4). Independent math and architecture reviews and re-reviews gave a
go for a development-level commit; their first round found critical defects, since fixed (rule, roles and statistic
now come from the policy registration and the market definition). T203-T207 stay open: deferrals and open review
items are listed in `services/pricing-engine/README.md`, and these tests are missing: concurrent and opposite-order
calculations, outbox-failure rollback, owner outage and malformed answers, REFERENCE, SPREAD and full MANUAL over
HTTP, exact band boundaries, three-way redistribution values and the contract's quarter golden.

## C3 — trader control and interchangeable provider adapters
- [ ] T301 Register S08 functional core, six-private-DB plan, provider
  mapping/health/sequence/receipt/evidence/schema, partner auth. FEED-01/03.
- [x] T302 Actual bounded REST push and SSE/WS pull synthetic provider,
  same normalized contract, resume/gap/duplicate and health; tests. FEED-02.
- [ ] T303 Register S13 scoped instructions/history/status and workflow,
  immutable old/new values and calculation audit. TD-01/02.
- [x] T304 Versioned MAIN/alternate profiles, main-line pointer, follow
  precedence and lock/expiry, version/conflict guards. TD-03; A05–06. A registered, unretired profile is required to
  price; no profile inherits from another and none is assigned to a player.
- [ ] T305 Durable idempotent orchestration, complete generation and
  ambiguity/status lookup, stale/out-of-order race and fail-closed suspension.
  TD-04; A04/A06/A12.
- [ ] T306 Provider security and trader audit genuine tests incl. negative,
  recovery, request limits; review and fix/re-review, evidence and commit.

C3 evidence (S08 only): sports-feed-adapter is built with push, snapshot, mappings, one SSE pull and a security
review with re-review (GO for a development-level local commit). T301, T302 and T306 stay open: no WebSocket pull,
provider health for an idle feed, OpenAPI or schema and sample files, general rate limit, mapping retirement, or
concurrency, restart and outbox-failure tests. The open limits are in the service README.

C3 evidence (S13): the first slice is built (instructions that reach CALCULATED or REJECTED), reviewed and re-reviewed.
T303 stays open: workflow to publication (needs S14), complete audit, and tests of overlapping attempts, database
guards and foreign-scope reads. T304-T305 are not started.

- [x] T307 Versioned derivative family configuration (line count, increment, distribution, sport, market type, profile,
  commercial constraints) in S13, canonical S10 identities without duplicates (DF-01, DF-02, DF-04; A16).
- [x] T308 Family recalculation of points and odds by S12 on a main-point or main-odds change, one generation published
  by S14, explicit refusal or suspension of unsupported derivatives (DF-03; A17-A19). Depends on an approved method
  by which the main quote moves the model's family.

- [x] T309 Calibration of the model distribution to the main line: method record, exact arithmetic, golden values,
  directional-consistency and settlement-share tests, independent mathematical review (DF-07; A21).
- [x] T310 Family membership in publication, view and realtime; withdrawal on reconfiguration or disabling (DF-08;
  A20, A22).
- [x] T311 Follow a main line whose points change, resolving unmapped lines to canonical markets (DF-09; A23).
- [x] T312 Fresh pricing and family generation after scheduled to live, failing closed (DF-10; A24).
- [x] T313 Recalculate families on activation or change of a model or pricing policy, never on a draft (DF-06).

## C4 — offered market and live board
- [ ] T401 Register S14 profile/DB and atomic scoped publication snapshot
  with expected owner revisions, dependencies and generation guards. BOARD-03.
- [ ] T402 Board intent + effective availability, scheduled/live/paused/
  terminal states, individual market suspend/resume/close, expiry and
  OFF_BOARD priority, explicit eligible resume. BOARD-01/02.
- [ ] T403 Real committed fact consumer paths from canonical owners/
  S08/S11/S12/S13; inbox, invalidation and idle freshness, bounded owner calls.
- [ ] T404 Actual API/DB/broker tests of board state, reprice/re-onboard
  race, stale data and terminal/restore, no financial effect. A08–09/A12.
- [x] T405 Independent operator/security review, fix/re-review, contracts
  and evidence commit.

C4 evidence (partial): S14 has board intent (on/off with a bounded-age S07 read) and atomic publication of one S12
generation; a profile offers one calculation of an event at a time. Independent architecture and security reviews of
the publication slice ended GO after their blocking findings were fixed (stale offers after off/on, mixed
calculations, torn offer read, missing snapshot pins, no offer revision). Trader suspend/resume/close, the
recording of lapsed offers, the S14 fact contract and the logical restore of its database in the catalog smoke drill
are built. T401-T405 stay open: owner facts through a broker, race/rollback/expiry tests and the T405 review.

Transport (partial): the S07 relay, the broker transport module and the S14 consumer of S07 facts are built and were
reviewed to GO for a local commit with the transport off by default. ADR-028 was accepted by the owner on 2026-12-26 with nine enabling conditions. The sandbox
composition, principals and access lists, alerts, restore and fault tests were open then; the K items below record
what has been built since, the S10 and S12 relays among it.

T305, first part: S13 prices and publishes an instruction with each state saved before the next owner call. Open: the
resume worker, expiry of unresolved instructions, their meter and alert, review.

## C5 — materialized experience and gateways
- [ ] T501 Register S35, independent projection DB, replay log/inbox,
  scope/version guards, bootstrap/rebuild and consistent generation. RT-01.
- [ ] T502 Query navigation and distinct live counts ordered independent
  of board filter, competitions/seasons/tournaments and event board,
  typed main/derived/prop group and price queries. READ-01/02.
- [ ] T503 Auth/scope/profile and bounded cursor/response, stale/lock,
  negative query plans and projection tests. READ-03; A07–08/A11/A14.
- [ ] T504 Register stateless API gateway allowlisted staff/player/partner
  paths, strip spoofing, scoped auth/deadlines/resource limits. RT-02.
- [ ] T505 Register stateless WebSocket gateway auth/ticket/origin/session,
  independent nav/board/markets/ticker, quotas, heartbeat. RT-02/03/04.
- [ ] T506 Snapshot+cursor atomic consistency, actual replay/delta/gap/
  resnapshot, authorized invalidation and re-onboard watch, logout/revoke.
- [ ] T507 Real distributed tests with separate clients and partner/trader
  update, subscribed different league, no refresh, offboard lock, failure
  and reconnect/restart, negative scope/flood/slow consumer. A06–11/A14.
- [x] T508 Review architecture, math, security and operator workflows;
  fix/re-review, update contracts/evidence and coherent commit.

C5 progress (partial, nothing above is ticked): S14 states authority and prices in its facts, renews authority, pages
a snapshot and relays; S35 projects board and offer facts and serves event and market reads of one book. Open: names,
navigation and ordering (T502), profile entitlement and cursors (T503), gateways (T504-T505), replay log, stream and
rebuild (T506), distributed acceptance (T507) and the reviews of the whole (T508).

T503, first part: the player view shows offers of the book's configured MAIN profile only, and none where no MAIN
profile is configured. Open in T503: cursors, bounds of the market list, query plans.

T502, first part: S35 keeps a card per board event (S07 at the board's revision) and the S06 names it pins, read in
the background with read-only credentials; no broker edge is added. Two new runtime reads, both under D011-10:
S35 to S07 (`events:read`) and S35 to S06 (`catalog:read`). Open: use of the cards in lists, detail, navigation and
competition reads (T502-T503), plan.md edges and runbook, review.

T502/T503, second part: event list and detail with names, sport, competition, season and start filters, start-time
order and a cursor bound to scope, filters and view generation. An event is listed only with the card of its board
revision; markets use the same rule. A page is not a stable multi-page snapshot: a board or start that changes between
pages can be met twice or missed. Open: navigation, competitions and seasons reads, market list bounds, query plans.

T502, third part: sports navigation with distinct live counts, and competitions and seasons of what is on offer;
nothing without a visible event is named. Sports with something live come first, then the configured order, then the
identifier; competitions and seasons by identifier. Tournament listing is the seasons read. Open: metadata beyond names,
query plans, the staff ticker history read, review.

T503: the market list of an event is paged (100 at most). Typed market groups by sport and template are built.
Open: query plans.

T506, first part: S35 keeps an ordered log of visible changes per book, appended in the transaction of each change,
with an epoch that ends old positions after a rebuild, a block or a restart, bounded retention, and entries for what
runs out of time. It is read by a use case only. Snapshot reads hand out the position and an internal endpoint returns
changes since it. Open: a published schema, sessions and revocation, the gateways.

T504: the API gateway forwards a fixed table of player, staff and partner routes with the caller's own token
(owner decision 2026-12-27). Built with a stateless service parent. Open: integration and partner config routes,
review, and the full image gate.

T505/T506, sessions: S35 opens temporary sandbox sessions for a book (single-use ticket, 5 min life, revocable,
ended with the credential that opened it) and reads the stream only on behalf of one. Open: the WebSocket gateway.

T505: the WebSocket gateway is built (ticket and origin handshake, subscriptions locked to the session's book,
polling delivery, quotas, heartbeat, stale and resnapshot notices). Its one path exempt from bearer authentication is
held to it by an architecture rule. Reviewed GO for the sandbox. The message schema is published
(contracts/realtime.v1.schema.json) and one end-to-end scenario runs against the real S35. Open: the staff ticker
channel, the other scenarios of T507, and a load test with slow readers before any limit is raised.

## ADR-028 enablement (owner conditions 2026-12-26)
- [ ] K01 Legacy cutover: exclusions recorded apart from deliveries; bounded relay scan (condition 4).
  Exclusion record and cutover test done. The relay reads a pending-marker table (owner approval of 2026-12-28).
- [ ] K02 Broker image lock, scan, SBOM, retention and resource bounds (2, 7).
  Locks, drift failure, scan, SBOM and bounds built for the gate broker. Open: the sandbox broker service (K11).
- [ ] K03 S35 projection generations and rebuild from the S14 snapshot (3).
  A restore of S14 with the broker on, followed by the rebuild, is drilled. No owner epoch is stated.
  Built and tested for a lost or restored S35 view. Open: an owner epoch in S14 facts and snapshot, or a read of the log
  to its recorded end, so that facts from before an S14 restore cannot win (needed in K05 before enablement).
- [ ] K04 S14 owner statements and reconciliation; withdrawal-race regression (3, 9).
- [ ] K05 Consumer-held positions and gap detection; retention-gap, restore and offset regressions (3, 8).
- [ ] K06 Bounded retry, quarantine and metrics (1, 8).
  Built and tested. Open: no meter for a view left blocked after its cause is gone; no tenant-wide block; no test of a
  well-formed fact with a malformed event id.
- [ ] K07 S10 relay and offer invalidation (9).
  Built and tested. Open: tests of a command in flight against a market fact, market reconcile, and the S10 cutover
  with a legacy row; the bounds stated in ADR-028 "Not built".
- [ ] K08 S12 relay; a newer accepted price locks only the offer it supersedes (9).
  Built and tested. Open: a command in flight against a price fact and price reconcile have no test of their own. The S08, S11, S12 and S13 facts are stated in contracts/facts/catalog-facts.v1.json and checked against what the tests write.
- [ ] K09 Invalidation commands for provider degradation, model retirement, trading suspension and policy, repeated
  until acknowledged (9).
  Model retirement, feed degradation, pricing policy and trading suspension built.
- [ ] K10 Per-service authentication, access lists and network isolation (6).
  Built for the sandbox override, not yet enabled; the services run against it in K11.
- [ ] K11 Drills, alerts, evidence and sandbox enablement (5, 8).
  Drill, alerts and runbook built; the broker stays opt-in until the conditions are reviewed.

## C6 — complete delivery
- [ ] T601 Extend root reactor/service registry, ArchUnit controls and
  Dockerfiles, isolated network permissions/role/db grants, health/metrics,
  Grafana and runbook. OPS-01/A14.
- [ ] T602 Full sandbox restoration and new-write proof six DBs, independent
  broker restart, offset ahead/behind rebuild, stale locks and no stale
  reopen. SIGTERM test tied to current boot. Preserve coordinated DR.
  OPS-02/A13/A15.
- [x] T603 Full acceptance A01–A15 traceability matrix with actual results;
  independent final architect/risk/security/operator reviews, re-review
  all blocking fixes, list deferred limits.
- [ ] T604 Update status/registry/ADR/contracts/docs/tasks, format preflight,
  commit changes with normal hooks and confirm clean final HEAD.
- [ ] T605 Execute full Local Quality Gate against exact final clean HEAD,
  actual totals, failures/skips and exit; write ignored logs and report.
- [ ] T606 Execute complete Image Gate against **same** clean HEAD, actual
  DR, new restores/new writes, isolation, drain, vuln/SBOM, broker/replay
  outcomes, and exit. No push. Report exact SHA/tree, evidence and state.

## Closing state (2026-12-28)

- Reviews: security, architecture, mathematics/risk and operator reviews found blockers, which were fixed and re-reviewed
  to GO (T405, T508, T603).
- Acceptance: [evidence/traceability.md](evidence/traceability.md). Cases marked partial there have no test for what it
  names.
- Open for the owner: the deviations in [remaining-gaps.md](remaining-gaps.md). Unticked tasks above stay unticked.
- The 60-second expiry of manual prices is still to be decided in the functional review.
- T605 and T606 are reported with the commit they ran on and are not written back here, so that the gated commit stays
  the final one.
- Nothing is merged and the broker is not enabled; both need the owner's approval.

