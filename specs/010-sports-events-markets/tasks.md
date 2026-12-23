# Spec 010 — Approved-task candidate and acceptance matrix

Status: approved. Mark a task complete only with path/commit and observed
test evidence; no unchecked requirements are implicitly waived. Add
`evidence/progress.md` as checkpoint journal a new session can resume from.

## C0 — Baseline and plan

- [x] T001 Verify starting branch/base, PR #10 merge/tree and evidence; hooks installed.
- [x] T002 Read authorities, required skills; repo-reader and architect produce
  bounded path-level file/dependency/test inventory.
- [ ] T003 Independently verify mandatory Spec 009 and Spec 008 closing
  prereqs, record evidence/status; no new financial code or migration.
- [x] T004 Record owner approval, decisions D010-1–12, explicit API/model sketch,
  authorization and transactions, migration/restore and verification plan;
  verify RT-01–05 boundaries against gateway-realtime, S14/S35 and RB-7.
- [ ] Exit: no unresolved blocking authority, prerequisite or security concern.

## C1 — Sports catalog

- [ ] T101 Register S06 per registry, Maven, native layout, private DB/Flyway,
  Docker and architecture tests; no speculative services.
- [ ] T102 Sports, competitions/seasons, participants and scoped versioned
  CRUD; idempotency and revision/archive constraints.
- [ ] T103 Scoring, periods, game-event type and statistic schema; activation
  rejects incomplete/invalid/cyclic/cross-sport definitions.
- [ ] T104 Authenticated internal commands/read DTOs; history queries,
  pagination, observability, audit and applicable durable local facts.
- [ ] T105 Unit, integration, concurrency, authorization and real DB tests;
  commit coherent checkpoint and update evidence.

## C2 — Event lifecycle

- [ ] T201 Register S07 Rich modular JDBC service/DB, contracts and gates.
- [ ] T202 Manual fixture/participants/optional roster with authoritative
  versioned S06 references and no remote call in transaction.
- [ ] T203 Status transition matrix, reschedule, append-only history,
  expected revision, durable receipt and mandatory atomic S07 outbox facts
  with deterministic message identities, versioned payloads and scope.
- [ ] T204 Family/relationship integrity including cycle prevention under
  concurrent insertion; bounded event snapshot/query API.
- [ ] T205 Real DB, HTTP failure/replay/scope and state-machine tests;
  verify no duplicate fact on replay/concurrent/refused mutations and rollback
  state/history/receipt on outbox insertion failure.
- [ ] T206 Implement EV-05/06 authenticated list filters (all/live/upcoming or
  documented equivalent raw statuses; sport, competition, season, date range),
  bounded stable pagination, scope validation and query-plan-backed DB indexes.
  No implicit current-day/live-time inference or cross-tenant count/lookup.
- [ ] T207 Document EV-07 envelope, payload, identity/version semantics;
  test real DB restart/restore, fact uniqueness and suspend/resume/end query
  transitions. No broker/relay/consumer. Commit C2.

## C3 — Market catalog

- [ ] T301 Register S10 Rich modular ORM-first service/DB and gates.
- [ ] T302 Versioned market type, sport-specific template, typed schema,
  explicit settlement rule reference and compatible period.
- [ ] T303 Concrete market identity, canonical encoding, exact lines,
  DB uniqueness and concurrent conflicts; validated pinned S06/S07 refs.
- [ ] T304 Stable selections, immutable defined snapshots, archive and
  internal read/list contracts; no price or offer fields.
- [ ] T305 Real DB/API, canonicalization property tests, failure,
  idempotency, revision, auth and concurrent duplicate tests; commit.

## C4 — Game concepts and vertical slice

- [ ] T401 Soccer event, first scoring team + period time, first scorer roster,
  period and alternate total fixtures. Prove invalid semantic counterparts.
- [ ] T402 Basketball quarterly total and player points; tennis set/ace
  and individual sides; American football signed spread and touchdown/yard.
- [ ] T403 Exercise real S06 -> S07 -> S10 manual workflow with actual
  authenticated HTTP and PostgreSQL, pinned revisions, cross-scope rejection,
  dependency timeout/no mutation, history and restore; commit.
- [ ] T404 Prove the Live Now foundation across multiple sports/competitions/
  tenant scopes (Argentina vs Germany synthetic example): status transitions,
  all/live/upcoming and narrowed lists, previous-day active fixture, market
  definition/archive independent of sporting status, durable fact replay and
  no leakage on foreign filters. Document RT-01–05 as later design, not tests
  of unimplemented WebSockets or S35 read models.
- [ ] Exit: no pricing, result evaluator, commercial rules, real publisher,
  consumer, WebSocket/SSE endpoint, public API or fake service.

## C5 — Delivery

- [ ] T501 Audit all reactor, registry, ArchUnit, Docker/build/Compose, test,
  image scan/SBOM, smoke, SIGTERM, network isolation, metrics/Grafana surfaces.
- [ ] T502 New per-owner DB restore exercise with representative data,
  receipt/history/reference and S07 outbox identity/live-query integrity and
  no changes to existing financial DR
  set; preserve all existing drills.
- [ ] T503 Update actual implemented service/domain and delivery docs, local
  runbook, next-spec map; scope and release blockers accurate. Handoff
  S07 live filters/facts to later S14/S35/gateway work, retain RB-7 and document
  RT-01–05 (independent navigation/board, book visibility, replay/resnapshot).
- [ ] T504 Independent architect, security-reviewer, operator-reviewer review.
  Address in-scope blockers and record exact unresolved non-blockers.
- [ ] T505 Format, commit with hooks, run Local Quality Gate and Image Gate
  sequentially on exact clean final HEAD; capture actual evidence.
- [ ] T506 Final English handoff per launch prompt. No push, PR, merge, release.
  If stopped, report last safe commit and exact resume task.

## Acceptance matrix

| ID | Required behavior | Minimum evidence |
| --- | --- | --- |
| A01 | Manual catalog and schema without feed; invalid draft cannot activate/use | S06 domain + PostgreSQL API |
| A02 | Stable identity, historical revision reads, archive keeps references | S06/S07/S10 DB integration |
| A03 | Fixture references valid active S06 IDs/revisions; foreign/unavailable/stale rejected | Real internal HTTP, DB unchanged |
| A04 | All supported event transitions, rejection of others, reschedule history | Table-driven tests + DB |
| A05 | Relationship cycle/self/duplicates rejected, concurrent cycle guarded | PostgreSQL concurrency |
| A06 | Canonical typed keys are equal across field order and 2.50 vs 2.5; 2.5 vs 3.5 distinct; signed side explicit | Property tests + DB uniqueness |
| A07 | Same canonical key + incompatible semantic revision conflicts, existing identity unchanged | Real DB |
| A08 | Selection shape, roster, period schema, scope validated; incomplete market cannot be DEFINED | Domain + API/DB |
| A09 | Football first-team + elapsed window, first half, roster prop and alternate lines; invalid window/subject rejected | Manual cross-service workflow |
| A10 | Basketball, tennis, American football schema/identity examples and invalid counterparts | Typed fixtures + integration |
| A11 | Same idempotency key/payload replays, changed payload conflicts; concurrent create no duplicate effect | All three authoritative DBs |
| A12 | Auth denied by default; operator/service permissions and cross-tenant IDs cannot leak/mutate | API security + DB |
| A13 | Remote I/O outside local write transaction; mandatory lookup timeout/refusal no write | Real HTTP fault injection + architecture |
| A14 | Immutable history and local fact/receipt atomicity; no events published | Transaction failure/restart tests |
| A15 | Separate credentials/network/DB; restore each with meaningful data, revisions and receipts preserved | Local image/restore drill |
| A16 | No financial regression, no weakening or skipping checks, no prohibited module edges | Existing suites + controlled-negative fixtures |
| A17 | Redacted observability, health, graceful shutdown, SBOM and no fixable HIGH/CRITICAL scan finding | Image Gate and inspection |
| A18 | Every requirement has evidence or explicit blocker; independent reviews and exact-head gates | Final report + logs |
| A19 | ALL/LIVE/UPCOMING (or equivalent statuses) combined with sport/competition/season/date; stable bounded pages; invalid/foreign filters rejected | S07 real HTTP + PostgreSQL and query-plan evidence |
| A20 | Cross-league live list enters on start/resume, leaves on sporting suspend/end/abandon; previous-day active event remains; market definition/archive cannot alter sporting status | Multi-fixture API integration |
| A21 | Every accepted lifecycle transition writes exactly one typed fact with deterministic identity, scope and revision; retries/stale/concurrent losers/refusals write none | Real PostgreSQL and concurrency tests |
| A22 | Fact insertion failure rolls back state/history/receipt; restart/restore preserves identities and query results | Actual failure injection + DB restore |
| A23 | Live Now future delivery contracts explicit: S14 availability, S35 scoped derived navigation, separate subscriptions, WSS, cursor/replay/stale; no actual consumer/gateway or RB-7 closure | Architecture review and documented handoff |
