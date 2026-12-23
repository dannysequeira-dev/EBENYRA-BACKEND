# Spec 010 — Sports, Events and Markets

Status: approved by the owner (record in `scope.md`). Scope and decisions: `scope.md`.
Revision 2 (2026-12-23): Live Now foundation.
This specification owns definition and sporting lifecycle, not trading or wagering.

## Authorities and context

- S06: `services/sports-catalog/README.md`, `docs/domains/d06.md`.
- S07: `services/event-lifecycle/README.md`, `docs/domains/d07.md`, `docs/domains/d10.md`.
- S10: `services/market-catalog/README.md`, `docs/domains/d11.md`.
- S09/D09 and later pricing/publication/bet/settlement cards define exclusions.
- Future read/delivery boundaries only: `services/market-publication/README.md`
  (S14), `services/experience-query/README.md` (S35),
  `docs/delivery/gateway-realtime.md` (WebSocket primary), and
  `docs/architecture/flows-and-contracts.md` (durable fact envelope).
  RB-7 in `docs/delivery/release-blockers.md` remains mandatory before the
  first real publisher or consumer.
- Constitution; ADR-013, ADR-014, ADR-015, ADR-016, ADR-018, ADR-026 and ADR-027.
  Review accepted decisions and source authority at `docs/sources/README.md`.
  The wider F1 in 003 remains proposed; do not treat unavailable source manuals
  as reviewed. Source gaps must not be filled with invented sportsbook rules.

## 1. Boundaries and conceptual model

```text
S06 Sports Catalog                 S07 Event Lifecycle
Sport -> Competition -> Season     Event -> EventParticipant
  |                                Event -> StatusHistory / Relationship
  +-> Participant                  Event -> pinned catalog references
  +-> ScoringSchema / Period                ^
  +-> GameEventType / Statistic             |
                    ^                       |
                    |                       |
S10 Market Catalog  +-----------------------+
MarketTypeDefinition -> MarketTemplate (Sport + type + period/schema)
Event -> Market (via event reference, NOT a database FK)
Market -> Selection(s)
Market -> typed specifiers + immutable semantic revision / rule reference
```

Arrows across owners are versioned references and authenticated contracts; they
are not object graphs across services. No shared sports-domain Java JAR.
All identifiers are canonical immutable internal IDs; display names, aliases and
provider IDs are never identity. Distinguish tenant, book and brand. Canonical
catalog facts are tenant-scoped in this synthetic phase; no book prices or real
book offering. Validate the caller's scope independently of request body.

## 2. S06 — Sports catalog

SC-01. Create, read, list, revise and archive sports, competitions within sports,
seasons within competitions, canonical participants (team or individual) within
sports, and their explicitly modeled membership where needed. Stable codes
within documented owner scope, distinct identity from names, DB uniqueness
and idempotent creation. Do not automatically deduplicate similar names.
Commands that would merge two referenced participants are not supported.

SC-02. Define a versioned scoring schema and period hierarchy per sport. A period
has a stable code, optional parent, ordinal when ordered, and explicit clock
basis (elapsed time, ordered segment, or no time). No cyclical period hierarchy,
duplicate period code or cross-sport parent. Do not enforce universal team sizes,
clock lengths, overtime or winning rules. Define only structural capabilities.

SC-03. Define versioned game-event type and statistic schemas (e.g. goal, card,
touchdown, ace, athlete points, corners). Identify the permitted subject
(event, team/side, individual), value kind (occurrence/count/exact decimal),
unit where relevant and the allowed period/clock capability. This is taxonomy,
not the record of an actual goal, score or result.

SC-04. Definitions start DRAFT; only an explicitly validated, complete
revision becomes ACTIVE. ACTIVE revisions are immutable; edits create a new
revision. Archival prevents new use but preserves historical reference resolution.
Never reuse identity; reject incomplete or incompatible references. Changes of
labels do not reinterpret previous semantic snapshots. Support historical
read by revision and bounded list with stable sort.

## 3. S07 — Event lifecycle

EV-01. Create a manual canonical Event with sport, competition and season
references, scheduled start (UTC Instant), participants and their roles, optional
explicit roster references for player props. Validate that IDs/revisions exist,
are active for new use, belong to the same tenant and sport and match competition/
season and role membership. Support team or individual events; do not assume
every sport has home/away teams. Minimum two distinct competing sides in the
synthetic competitive examples; avoid a universal rule for all sports.

EV-02. Store canonical identity, revision, manual actor/reason, source,
correlation and append-only status/schedule history. Stable owner-scoped fixture
key and operation idempotency prevent duplicate submission; do not infer
duplicate fixtures by same teams/date. A reschedule retains event identity and
records previous time and reason. A sport catalog change must not silently
rewrite a pinned event. No observed match data.

EV-03. Manual sporting status is not market availability. Supported transition
matrix for this narrow slice (each successful mutation takes expected revision):

| Current | Next |
| --- | --- |
| DRAFT | SCHEDULED, CANCELLED |
| SCHEDULED | IN_PROGRESS, POSTPONED, CANCELLED |
| POSTPONED | SCHEDULED, CANCELLED |
| IN_PROGRESS | SUSPENDED, ENDED, ABANDONED |
| SUSPENDED | IN_PROGRESS, ENDED, ABANDONED |
| ENDED, CANCELLED, ABANDONED | None |

DRAFT is not usable for new market definition until scheduled. Reschedule in
DRAFT/SCHEDULED/POSTPONED only; an explicit transition back to SCHEDULED after a
postponement requires a valid schedule. Corrections, provider authority and
automatic clock-driven transitions are deferred. ENDED is not a confirmed
result. CANCELLED/ABANDONED do not imply a void/payout. Duplicate same command
returns existing receipt; stale or invalid transition fails without history write.

EV-04. Explicit typed event relationship (parent/child, related, family
membership using stable IDs; same tenant). For parent/child require acyclic
hierarchy, no self-links, no duplicate links; enforce cycle prevention under
concurrent writes, not just a best-effort precheck. No correlation coefficient,
automatic related-leg acceptance, cascade settlement or suspension rules.
Do not automatically change other event or market status.

EV-05. Expose the current event snapshot by ID and historical snapshot by
revision. Include event ID/revision, tenant scope, canonical sport, competition
and season IDs, sporting status, scheduled start, last accepted status change
time, sport schema revision and eligible participant references. Preserve old
revision reads for market identity. Provide an authenticated, versioned internal
list contract with optional combinable sportId, competitionId, seasonId,
sporting status and scheduled-start range (UTC, explicit half-open interval).
Omitting sport/competition/season means all authorized events, not one default
league. Validate syntax and apply filter predicates only within the authorized
scope using pinned owner-local references. Unknown or foreign reference IDs and
incompatible hierarchy combinations return a scoped empty result or the same
safe refusal; never disclose cross-tenant existence. Reject malformed filters,
unknown status values and invalid ranges. Do not fan out to S06 on each list
request simply to validate filters; if existing mandatory authorization is
unavailable, fail closed. Never broaden scope because a filter is invalid.
Apply filters in the owning database, with bounded page size and deterministic
ordering (scheduled start
then canonical ID), not by fetching every record into application memory.
Document actual API parameters, errors and pagination behavior; do not imply
an atomic snapshot across separate pages during concurrent writes.

EV-06. Define lifecycle query presets as additive internal contract semantics:

| Preset | Canonical sporting-status filter |
| --- | --- |
| ALL | No additional status restriction within authorized scope |
| LIVE | IN_PROGRESS only |
| UPCOMING | SCHEDULED only |
| Explicit status filter | Requested valid sporting status |

An implementation may expose these presets or equivalent documented canonical
status predicates; test their exact semantics at the API boundary. Do not accept
conflicting raw and preset filters silently. ALL is an internal operator view,
not permission to expose draft/historical/private fixtures to players. UPCOMING
denotes scheduled status, not an automatic clock transition. LIVE is based on
explicit lifecycle status, not scheduled start <= now. No default current-day
cutoff on a live query: an ongoing event that began yesterday remains eligible
unless the caller explicitly supplies a date bound. Sporting SUSPENDED is a
distinct pause; it leaves LIVE and returns when the fixture resumes. Market
suspension is a separate S14 concern and never changes this sporting status.

Provide appropriate owner-local DB indexes for cross-competition live lists
and filters commonly used by sport/competition (e.g. scope + status + sort key,
and scoped filter variants justified by query plans). Evaluate the actual SQL
and document index choices; avoid speculative index proliferation or
unmeasured performance/SLA claims. No cross-service SQL or multi-service scan.

EV-07. Mandatory durable lifecycle/schedule facts for S07. In the same local
transaction as the accepted state, revision, status/schedule history and receipt,
write a producer-owned outbox record. Use semantic event types consistent with
the S07 card: EventCreated (including initial status), EventScheduled,
EventInProgress (start or resume), EventEnded, EventPostponed, EventCancelled;
also EventSuspended and EventAbandoned for the transitions defined in EV-03,
EventRescheduled for a changed schedule, and EventFamilyChanged for a changed
relationship. A reschedule that also changes status emits both relevant
documented facts for the same accepted revision.
Every successful status transition MUST produce precisely one corresponding
lifecycle fact; creation is a separate fact, not an implicit transition.
Replayed commands return the original receipt without a new revision, history
entry or fact. Reject invalid, refused, stale or failed writes with no new
fact. If outbox persistence fails, roll back state/history/receipt. No outbox
writes on query. Never infer an actual goal/score or official result from these
facts.

Follow the accepted contract envelope: stable eventId (message identity, not
fixture identity), eventType, schemaVersion, aggregateType, aggregateId (fixture
ID), aggregateVersion (accepted event revision), tenantId, bookId only when the
fact is genuinely book-scoped, occurredAt and recordedAt UTC, correlationId,
causationId, traceId, producer, actor/classification, jurisdictionRef,
idempotency key reference and payload hash as applicable under the accepted
envelope; omit inapplicable values rather than fabricating them. The canonical
fixture lifecycle is tenant-scoped; never label it with a fabricated book
because a caller happened to use one. Include canonical sportId, competitionId,
seasonId, previous/current status (previous absent for creation), scheduled
start and changed references/times where relevant in the versioned payload.
Use deterministic stable message identity and enforce unique eventId plus
`(aggregate_id, event_type, aggregate_version)` within the owning store.
Aggregate versions increase on accepted mutations; multiple distinct fact
types in one revision are distinguishable, and a per-aggregate version is not
a global stream cursor. Do not require a contiguous revision stream across
unrelated facts. Retain facts in the local store; never publish them here.
Test real PostgreSQL replay, concurrent updates, failed local transaction,
restart and restore including preservation of exact persisted fact identities.
Document schemas with concrete examples, including start, suspend/resume and end.

## 4. S10 — Market catalog

MC-01. A MarketTypeDefinition provides a canonical type code and typed
SpecifierSchema plus allowed selection shape/roles. MarketTemplate binds a type
revision to one sport and supported period/statistic/event-type schema revisions,
with a versioned symbolic settlement rule contract ID and version. Template
cannot activate with missing/incompatible fields. A type can be reusable across
sports without forcing universal period or scoring semantics. No rule compiler.

MC-02. Create a concrete Market for a canonical eligible fixture (scheduled,
in-progress or suspended for definition only; reject draft/postponed/terminal
fixtures for new definitions). Select an active compatible template and explicit
period. Check current authoritative references before local commit,
retain precise snapshot IDs/revisions. Market and initial selections may be
created atomically; no incomplete market may transition to DEFINED.

MC-03. Canonical unique market business key:
`(tenant, eventId, marketTypeId, periodId, canonicalSpecifiers)`.
Use an unambiguous typed canonical encoding, deterministic field order, bounded
text/key lengths, exact BigDecimal for point/statistical lines, normalized
numeric representation (including zero), explicit required/optional fields.
Reject unknown keys, duplicate fields, invalid types, range/scale overflow,
mismatched units, invalid clock basis and foreign references. Avoid ambiguous
string concatenation; if a digest is used, also compare full canonical value.
DB uniqueness is mandatory; concurrent creation returns one identity or
a deterministic already-exists/conflict result. No floats/doubles. Different
semantic point lines (including signed lines with explicit subject/side) are
different markets; equivalent representations of the same mathematical value
do not create duplicates. Definition revision, label and order alone are not
identity. Incompatible semantic change for an existing key is a conflict, not
silent reinterpretation or another market with the same key.

MC-04. A Market owns stable Selections, unique by canonical selection key
within that market (typed outcome/side/participant option as appropriate).
Validate the selection shape against the template and event participant/roster
snapshot. Persist a versioned semantic snapshot including period, specifiers,
type, template, event and reference revisions; immutable once DEFINED.
Reject duplicate, foreign, missing or incompatible options. Do not model a
selection as an odds value, bet or accepted ticket.

MC-05. DRAFT -> DEFINED -> ARCHIVED (DRAFT -> ARCHIVED allowed).
Only complete and structurally valid markets can be DEFINED. A symbolic rule
reference may remain unresolved for actual settlement; explicitly expose that
limitation. DEFINED means definition completeness only; never OPEN/OFFERED/
PUBLISHED/AVAILABLE. Archival prohibits new use but preserves all identity
and history. Do not mutate DEFINED contract meaning; define a new distinct key
where appropriate or refuse semantic correction pending an approved policy.

MC-06. Query market types/templates by sport/period, markets by event,
and a concrete market and its selection snapshots. Authorized bounded pages,
stable ordering, explicit state/revisions, no odds fields, no player-facing API.

## 5. Typed conditions, props and alternate lines

GC-01. Structural primitive types: exact scalar line, enum/boolean option,
canonical participant reference and scope, sport event/statistic type reference,
period reference, and optional bounded period-relative elapsed-time interval
with explicit inclusivity. Use a small closed set of validated fields and
combinations in typed schemas, not arbitrary executable JSON, expression
language, scripts, SQL or generic rule engine. A time condition must be valid
for the sport/period clock basis. Use elapsed integer seconds in the synthetic
fixtures; document the chosen interval convention `[start,end)`.

GC-02. Distinguish the condition from the selection. Example: a hypothetical
football fixture has participants Argentina and Brazil; a first-scoring-team
market conditioned on elapsed time before 20 minutes uses GOAL occurrence,
first occurrence, period clock and interval [0,1200) seconds, with a team
selection; a separate market for an elapsed-time window starting at exactly 20:00 must
declare its own interval explicitly, e.g. [1200,1260).
Neither example specifies universal displayed-minute, stoppage-time, no-goal,
dead-heat or payout rules. The structural contract must distinguish these
markets and reject impossible period/statistic/participant combinations.
A period market, alternate spread or team total is a different concrete market
when its key changes, not an odds mutation or automatic derivative calculation.

GC-03. Acceptance fixtures: football match result selection shape, first
scoring team + time condition, first goalscorer (only if on explicit event
roster), different goal-total lines and first-half market; basketball quarter,
team total and athlete points; tennis set/ace and individual sides; American
football spread with signed line and explicit side, touchdown/yard prop.
These are synthetic schema/identity cases, not house rules or bets. At least
one invalid counterpart per family. No need for comprehensive sport catalogs,
commercial market coverage, automatic market generation or realistic odds.

## 6. Cross-cutting contracts

X-01. Use existing authenticated operator and service-to-service conventions,
least-privilege per-service permissions, tenant checks on queries/commands,
redacted audit and correlation. For this synthetic slice restrict the operator
interface to configured authorized context; no cross-tenant sharing or new
identity provider. Reject missing/invalid auth and wrong scope consistently.
Public access, tenant provisioning, maker-checker policy expansion are deferred;
no bypass of existing maker-checker where applicable.

X-02. Mutating requests require owner-scoped idempotency key, canonical payload
hash and durable receipt (same key/same semantics returns original response;
different payload conflicts). Require expected revision for updates. Atomic
state/history/receipt and applicable outbox writes; test real concurrent replays.
No network access or foreign call within the local write transaction. On an
authoritative remote timeout, transport error, missing reference, invalid scope
or observed stale revision, refuse without mutation. Reads precede local write;
pin the validated version; no promise of a distributed lock or atomic cross-
service validation. Existing references may become archived; historic reads
remain valid; no new use of observed inactive versions. Describe this race and
future revalidation requirement, especially before offering/wagering.

X-03. Local durable outbox records for required card facts, including every
S07 lifecycle transition in EV-07, have stable event ID and uniqueness on
aggregate ID/type/version, explicit schema version, scope and correlation.
Preserve atomic state/history/receipt/outbox writes. No real publisher or
consumer, relay or broker. Do not mark RB-7 closed. Preserve the existing
financial outbox untouched; API reads do not constitute a distributed event
consumer.

X-04. Versioned internal HTTP/JSON contracts, DTOs and errors following repo
patterns. Document request/response examples, stable machine codes and failure
matrix. No framework types in domain-core, persistence entities in APIs, SQL as
business policy, dependencies between services' Java modules, ambient shared
transaction, or invented cross-service foreign keys.

X-05. New private service DBs, independent credentials, Flyway, bounded queries,
readiness/liveness, structured logs/metrics/traces as applicable, Grafana
service views and operational instructions. Database restoration is tested
locally with actual data and pinned references; never assert global restore
consistency or amend financial coordinated DR scope. No new financial effects.

X-06. Correctness and safety precede breadth. If an approved authority or
existing auth/transport contract contradicts a requirement, document the exact
conflict and stop the affected change. Do not use mocks as evidence for actual
PostgreSQL integrity, real internal HTTP failure or restored data. See plan and
tasks for acceptance criteria.

## 7. Future Live Now and real-time delivery boundary (design contract only)

RT-01. S07 owns canonical sporting status and fixture identity. S14 owns
book-scoped market offer/suspension and availability, including freshness.
S35 will consume authorized canonical and publication facts to construct
scoped, eventually consistent navigation and event-board read models.
It must not own or change the underlying sporting status. The Live Now
board filters visible IN_PROGRESS fixtures independently of market tradability;
book/tenant entitlement and visibility policy may hide a fixture altogether.
A match can stay live during market suspension; this does not authorize bets.
A sport is never marked live by mutating S06 Sport. Future navigation derives
liveEventCount from distinct visible fixture IDs (not market or selection
counts), and derives hasLiveEvents from count > 0. A sport with at least one
live fixture moves above sports with zero live fixtures; preserve the normal
configured order (and stable ID tie-break) within each group. Start/resume,
end, sporting suspension/abandonment and changes in book visibility must
update counts. Do not infer zero from a failed/stale projection. Canonical
status facts are tenant scoped; do not broadcast raw facts across books.

RT-02. Future player contract examples, not endpoints to materialize in 010:
`GET /events?view=ALL` (all eligible visible board events),
`GET /events?view=LIVE` (all visible live events across leagues),
`GET /events?view=UPCOMING`,
`GET /events?view=LIVE&sportId=<sport-id>` and
`GET /events?view=LIVE&competitionId=<competition-id>`.
Use canonical IDs, combine compatible filters, and derive verified book
context from auth. Exact public paths, board history/date defaults,
entitlement and freshness policy require the later scoped spec.
The S07 internal filters are not a substitute for public visibility policy.

RT-03. Future notification flow: S07 transactional outbox -> approved
broker -> S35 scoped projections (also consume S14 availability facts) ->
stateless authenticated WebSocket Gateway -> player UI. Follow
`docs/delivery/gateway-realtime.md`: WebSocket/WSS primary; SSE only if
separately justified. The player app maintains independent logical
subscriptions (one physical connection where appropriate):
(a) sports navigation across all visible leagues of its entitled book;
(b) event board with the current sport/competition/view filter.
Changing the board's league never unsubscribes the navigation view.
When a different sport goes live, its sidebar entry can move up and display
a live indicator without interrupting the current board or selection.

RT-04. Later projection/gateway implementation must support consistent
snapshot plus cursor, bounded replay or resnapshot, event ID dedupe,
version-aware ordering and detection of missing/stale updates, reconnect
and explicit stale/degraded display. Use an independent projection stream
cursor, not wall time or a fixture version as a global sequence. Revocations,
book scope, per-subscription authorization, resource bounds and slow-consumer
recovery are required. No real-time UI update grants acceptance authority.
RB-7 must be resolved and tested before the first real consumer or publisher.
S07 supplies persisted versioned snapshots and facts now; no broker,
relay, inbox, S35 projection, sidebar counters/ordering implementation,
public API, WebSocket/SSE endpoint, or snapshot+cursor/replay engine in 010.

RT-05. Later end-to-end acceptance scenario (not a claim of implementation):
while a player views a different league, a hypothetical Argentina vs Germany
fixture changes SCHEDULED -> IN_PROGRESS. An entitled book's navigation
shows Soccer live and above inactive sports without changing the player's
selection; general Live Now includes the fixture, a different league's
filtered board does not, and the correct league's Live Now does. Market
suspension alone leaves sporting live status unchanged. The last visible
live fixture ending or sportingly pausing removes the live marker;
duplicate/reordered messages and reconnect do not inflate counts or
leave a permanent marker. A different, non-entitled book sees no fixture
or count change. Spec 010 acceptance proves the S07 status, filter,
atomic facts and tenant isolation foundations using real DB/API tests,
not a mock claiming that future consumers or browser behavior exist.
