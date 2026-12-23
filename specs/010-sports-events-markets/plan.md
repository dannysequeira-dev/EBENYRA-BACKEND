# Spec 010 — Implementation plan

Status: approved by the owner together with scope, spec and tasks. Checkpoints are
ordered; do not start a dependent checkpoint until its prerequisites pass.
Prioritize a working manual vertical slice, then the typed examples and delivery
evidence. No permission to start subsequent specs. Revision 2 adds live query
and lifecycle-fact evidence within C2/C4, not a new deployable.

## C0 — Verify main and evidence (no production-code change)

Start from a clean checkout of approved main in the dedicated feature branch.
Verify `git log -1`, `git rev-parse HEAD^{tree}` and the merge message against
`scope.md` (before staging the supplied spec files). The only initial untracked
files may be this approved spec package. If the base differs, inspect the reason
and stop for owner intervention if it includes unapproved changes.

Read the repository operating contract, constitution, delivery handoffs and
affected authorities. Use repo-reader for a short path-indexed inventory of
existing auth, commands/receipts, HTTP client/server contracts, test support,
Maven profiles, registry, module gate, Compose, restore, telemetry and hooks.
Inspect actual current files; do not design against assumed packages.
Read the future gateway/S14/S35 contract references in spec.md to align the
S07 facts and queries; do not materialize those services.
Use architect to review the three service boundaries and proposed model against
ADR-026/027; load ddd-hexagonal, architecture-testing,
service-architecture-migration and saga-outbox-inbox for relevant work. Also
load quality-gates, docker-platform and actual relevant language/API/data skills.

Reuse the completed Spec 008 review evidence; do not rerun its migration.
Have architect and security-reviewer independently review the merged Spec 009
diff for the mandatory admission/epoch invariant and its test coverage; operator-
reviewer examines recovery/drill evidence. Confirm the checked gate evidence and
merge-tree equivalence; if needed use available local checked evidence and
targeted deterministic tests/reversible baseline checks in a separate temporary
worktree. Never modify merged main or commit a mutant. Record which evidence
exists and what remains absent; do not invent failing-baseline or independent
review results. Where mandatory acceptance cannot be evidenced, pause before
C1 with exact missing evidence; do not reopen unrelated recovery issues. Reconcile
stale spec 008/009 and delivery status accurately, preserving optional blockers.
Record explicit owner approval (the owner's actual launch message) in scope,
not an invented historical decision. A material architecture, auth, source
or ADR conflict requires owner review; otherwise continue without another
routine checkpoint confirmation.

Save `evidence/c0-baseline.md` with base SHA/tree, source/authority map, concrete
module and API layout, test plan, reviews, execution order, risks and rollback.
No rewrite of the constitution or accepted ADRs. No broad infrastructure changes.

## C1 — Materialize sports-catalog (S06)

Implement SC-01–04 and X requirements. Use native Light DDD layout with domain
model/ports/use cases pure of persistence, adapter DTOs and explicit application
transactions. ORM mappings in owning adapter only, separate domain representation,
Flyway schema authority, Hibernate validation/no auto-DDL/open-in-view,
no hidden lifecycle business logic. Identify exact JPA dependency additions
from the existing approved BOM; do not change unrelated dependencies.

Implement initial private DB and documented unique keys, revision/receipt
constraints, scope keys, optimistic concurrency and immutable active revisions.
Add create/activate/archive and historical/current read/list contracts;
include complete versioned sports and typed event/statistic/period schemas.
Register service and deployable in all authoritative registries and checks.
Run targeted unit, architecture and PostgreSQL tests; exercise API in container
or integration environment. Commit evidence and coherent changes using hooks.

## C2 — Materialize event-lifecycle (S07)

Implement EV-01–07. Follow exact ADR-026 physical module graph and registered
Rich DDD profile: framework-free domain-core; application and domain-service
use cases as prescribed; explicit HTTP inbound, dataaccess and outbound
integration adapters; container wiring; messaging only as required by its
approved profile/contracts, never dummy executable modules or relays. Reuse
local non-financial infrastructure only where already authorized; no use of
the financial admission/fence in an ordinary sports write.

Use JdbcClient and Flyway. Local transaction includes state, history and
receipt and mandatory deterministic S07 outbox facts for creation/status/
schedule and relationship changes; expected revision, explicit transition and
atomic relationship integrity. A failed/replayed command may not create a new
fact, and outbox insertion failure rolls back state, history and receipt.
Authoritative S06 queries use existing
authenticated internal HTTP integration, bounded timeout, no transaction
held across network. Record immutable referenced snapshot; support historical
lookup. Implement bounded server-side event queries with combinable scope,
sport, competition, season, status and explicit optional schedule range.
Provide ALL/LIVE/UPCOMING semantics or documented equivalent raw status
predicates. Never use scheduled time as an implicit live transition.
Include cross-competition live results, stable sort/page behavior, appropriate
DB indexes and documented query plans for representative filters. No public
book board, navigation counters or projection in S07. Document the lifecycle
payload/schema and monotonic aggregate versions for future consumers following
ADR-015 and the accepted envelope. No relay/publisher/consumer.
Test wrong scope and invalid filters, including cross-tenant IDs, invalid
catalog, dependencies down, duplicate and concurrent transitions, cycle/
concurrent link prevention, rollback on failed fact insert, restart and restore
of exact outbox identities. Register, validate, commit.

## C3 — Materialize market-catalog (S10)

Implement MC-01–06. Same Rich model boundaries as S07; ORM-first JPA adapter
with explicit JDBC only for justified locking/conditional paths. DB uniqueness
backs semantic key and selection key, domain validation owns rules. Define
types and compatible sport-specific templates; create a concrete event market,
validated selections and immutable definition revision. Real authenticated
S06/S07 read adapters and fail-closed timeouts. No SQL across service DBs,
no financial operations, no real-time publication.

Test market and selection canonicalization, same-key semantic conflict,
concurrent insertion and caller replay, referenced versions, invalid
period/participant/statistic combinations and archive semantics. Query by
event and scope. Document internal DTOs and symbolic settlement rule
references. Register, validate, commit.

## C4 — Typed game concepts / cross-service manual vertical slice

Complete GC-01–03 using the existing three owners; add no fourth service.
Prove the multiple-sport examples through a real integration workflow:
create/activate sport, catalog definitions/participants, manual event, market
type/template, concrete market/selections and read exact identity/revisions.
Use isolated synthetic fixture data only. For football prove combined
first-scoring-team and time condition; alternative line and period identity;
roster-specific player prop. For basketball, tennis and American football
prove typed schemas and invalid variants. Do not implement an evaluator,
probability derivation, observed match facts or settlement. Do not claim
commercial sport coverage. Use the synthetic Argentina vs Germany scenario:
create fixtures in multiple competitions/sports and tenant scopes, transition
one to IN_PROGRESS, check all/live/sport/league/season filter results including
an ongoing fixture from the previous day, then suspend/resume/end it and
verify exactly-once local state/history/facts across retries. Do not conflate
market definition with market availability; test that market definition or
archive has no sporting-status effect. Record RT-01–05 as future integration
contract design, with no false claims about WebSocket push or player UI.
Commit tests and implementation where coherent.

## C5 — Integrate, review, verify and hand off

Inventory registration surfaces instead of assuming a file list is complete:

- Root reactor, service profile registry, architecture test project/module graph
  and positive/negative architecture fixtures; register each new deployable.
  Preserve exact fenced financial services, gates and admission invariants.
- Independent Dockerfiles, existing sandbox Compose, test service environment,
  isolated database/role credentials, health, shutdown and dependency checks.
  Use an isolated local catalog DB cluster if required by existing network
  isolation; no financial or recovery-control credentials/network access.
  No new external port, real secret or deployment target.
- Extend the existing image, Dockerfile, smoke, SIGTERM, SBOM/scan and per-DB
  restore coverage to all three new images and databases. Preserve the existing
  financial coordinated DR drill and fixed registered set; add separate new
  owner-db local restore smoke and dependency/reference checks. Do not modify
  the financial disaster-recovery manifest/protocol. Use actual DB dumps and
  restores of meaningful synthetic records (including revisions, receipts,
  exact S07 outbox facts and current lifecycle query results).
- Structured redacted logs, low-cardinality metrics, existing trace/correlation
  conventions, Grafana global/per-service visibility and minimal operational
  runbook. No latency/SLO claims without measurements.
- Update service/domain cards, registry, current docs and 003/roadmap mapping
  to reflect exactly the implemented subset and the next proposed spec.
  Preserve open release blockers, no G3/G6 claims. Include a handoff for later
  S14/S35 and the WebSocket Gateway: fact schema/examples, query filters,
  independent navigation/board subscriptions, visibility boundary and proposed
  public views. Flag RB-7 and snapshot/cursor/replay as future prerequisites.

Run actual targeted tests after each checkpoint. Independently review final
diff: architect (profiles, persistence, boundaries, tests), security-reviewer
(scope/auth, injection, replay, dependencies, secrets, regression of fence),
operator-reviewer (manual workflows, restore, operational errors). Reviewers
read files and tests independently; reconcile findings; no self-certification.
No risk math review is needed because no pricing or payoff is implemented.
Resolve only in-scope blocking findings and rerun affected tests. Record
non-blocking findings with owner and follow-up, no concealment.

Run actual repo formatter and lint as applicable. Produce the final coherent
local commit(s) with mandatory hooks. With no other gate running, run both
`sh scripts/check-local.sh` and `sh scripts/check-images.sh` against the same
final clean HEAD. Both must exit 0; preserve evidence for the exact commit.
Do not use publish wrapper during this run (it pushes). Capture gate output,
test counts, restore details, DR, drain and scan/SBOM outcomes; store runtime
logs in the existing ignored artifacts area, not tracked secrets. If a tracked
evidence update changes HEAD, it must be committed and both gates rerun. Avoid
an infinite evidence-commit loop: final exact-head results live in ignored
artifacts plus the terminal handoff. Do not synthesize checked-publish manifests.
The owner will run the official checked-push wrapper later.

## Risks and rollback

- Financial regression: no change to financial service code, dependencies or
  migrations. Existing coordinated DR and complete regression gates remain.
- Cross-owner race or dependency outage: validate latest applicable authority
  before write, pin version, refuse observed invalid/stale/unavailable data;
  do not claim distributed atomicity or use stale cached eligibility.
- Live navigation correctness: explicit status filter (not wall time),
  transactional facts, deterministic message identity, tenant-scoped query
  results, documented indexes. Later read projections must dedupe and handle
  slow/stale/gapped streams; never claim browser consistency in 010.
- Revision/line identity: DB constraints, deterministic canonicalization,
  property and concurrency tests; preserve history, no destructive cleanup.
- Incomplete auth and source decisions: stay synthetic, least-privileged;
  unresolved authority blocks affected action, not an excuse for a mock policy.
- ORM mapping/fetch and scale: explicit fetch boundaries, bounded pagination,
  database integrity tests and no N+1 in documented important list paths.
- Memory: gates serial; leave financial drills intact; if OOM or external
  scanner finding occurs stop and report (no bypass or dependency remediation).
- Rollback: local feature branch, discrete commits, new databases only; before
  merge owner may discard/revert branch. Never delete existing volumes, rewrite
  published history or apply migrations to an existing owner's database.
