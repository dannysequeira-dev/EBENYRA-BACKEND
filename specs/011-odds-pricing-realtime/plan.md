# Spec 011 — implementation plan

Approved scope is supplied by the owner launching START-CLAUDE-011.md.
Do not infer approval of any other material decision. Execute checkpoints
in order and keep evidence durable. A stopped run remains incomplete.

## Required authority (C0)

Read CLAUDE.md, .specify/memory/constitution.md, docs/architecture/README.md,
docs/architecture/service-profiles.json, docs/adr/README.md, docs/roadmap.md,
docs/delivery/{README,claude-start,architecture-migration,implementation-progress,
release-blockers,release-gates,gateway-realtime}.md, docs/engineering/
{claude-workflow,hexagonal-architecture,modular-service-architecture,
architecture-testing,local-quality,container-platform}.md and the relevant
accepted ADRs (013, 014, 015, 018, 020, 024 D3, 026, 027; identity/tenant ADRs
when applicable). Resolve exact names from the ADR register. Read the eight
deployable cards (S08/S11/S12/S13/S14/S35 and gateway design), S06/S07/S10,
D08/D12/D13/D14/D15/D16/D06/D07/D11, docs/sources/README.md and
references/source-notes.md. Load repository knowledge excerpts only as needed.
Read Spec 010 contracts, review patch and final evidence; Spec 009 closure
and reconciliation epoch decision. Inspect current files, not stale design
text. If source 01 is not mounted, record the limitation; owner-approved
synthetic pricing rules herein are explicit, not missing production policy.

Use repository skills ddd-hexagonal, architecture-testing, service-architecture-
migration (structural changes), saga-outbox-inbox, quality-gates, docker-platform,
and the actual relevant language/API/data/math/security skills discovered in
.claude/skills. Read named .claude/agents definitions and settings. Follow
opusplan: Opus plan, Haiku repo-reader for bounded inventory, Sonnet
backend-implementer for implementation, Opus architect/risk-reviewer/
security-reviewer/operator-reviewer for independent critique. Verify actual
roles; no new external providers or global settings. Graphify is optional
navigation only, verify findings from code. Main agent coordinates, reviews
output, resolves only decisions already approved and records results.

## Checkpoints

| Checkpoint | Deliverable | Required exit |
| --- | --- | --- |
| C0 | Verify baseline and exact authorities; predecessor tests/evidence; precise RB-7 inventory plus broker and topology ADR proposal; review implementation plan. | No unsatisfied predecessor or RB-7 prerequisite assumed away; material conflict stops. |
| C1 | RB-7 compliance proof; nonfinancial forward migrations/required safe fact changes; generic inbox/outbox/relay foundations (no live publisher until documented global closure); broker selection, contract and sandbox integration after approval boundary. | Independent architecture/security/recovery review and actual DB tests for identities, recovery D3 and duplicate/transaction invariants. If finance required STOP. |
| C2 | Register S11 and S12, DBs, profiles, mathematical core and immutable versioned policy/model/price flow. | Golden + property + DB + API tests, independent risk/math and architect review. |
| C3 | Register S08 and S13, trader workflow, provider scope/mapping and authenticated REST/SSE/WS synthetic ingress. | Real API/DB provider/trader receipts, race/fault/precedence tests; review security/operations. |
| C4 | S14 publication & real broker-driven owner changes; board, offer, scope, freshness and generation guards. | Real process/API/DB integration with S07/S10/S12/S13, off-board/freshness/terminal and restart tests. |
| C5 | S35, API gateway and WebSocket gateway, durable projection log and scoped read API. | Actual end-to-end snapshot + updates, reconnect/replay, independent nav, league and props, security and load bounds. |
| C6 | Full integration, restore/drain, review rechecks, gates and owner handoff. | All requirements and acceptance covered, exact clean final HEAD passes gates; no push. |

## C0 practical preflight

Verify current branch is feat/spec-011-odds-pricing-realtime based on
e84cb3a (or a later owner-approved equivalent baseline; record why).
Compare PR #11 head/tree vs squash tree if local refs available, PR
gate evidence and owner confirmation; missing head object may require a
read-only authorized fetch, but never fabricate a match. Check git status:
only new approved spec files expected; preserve owner edits and other
branches. Read existing hooks scripts and verify installed, inspect
Docker availability/memory, volumes and compose project ownership, test
profiles and artifact paths. Reconcile stale docs only from evidence. Do
not rerun prior full gates just to reconstruct evidence; baseline required
checks and repository hooks still apply. Before implementation, run
targeted baseline arch/catalog checks as appropriate; establish C0 evidence,
including whether prior F1/review limitations remain, no regression claim
without evidence. Record unresolved spec 009 items and RB-15 as open.
Use tests in actual source for diagnosis, not snippets from chat.

C0 design review must inventory existing financial *and* nonfinancial
outbox facts/RB-7 and source constraints. The release register says
mandatory before first real publisher/consumer. If the prerequisite needs
financial code or migration, stop with paths, behavior, tests and an
isolated proposed follow-up; no actual financial patch, Kafka relay or
consumer. Do not treat scope as permission to close RB-7 by removing
financial coverage or ignoring historic identity. Write safe resume point.
If merely C0 evidence shows existing compliance, document and obtain
independent review then C1 tests prove it. No ambiguity about material
authorization: the owner has approved this scope only by launch.

If compliant, choose supported Apache Kafka in KRaft mode, single node
isolated sandbox. Exact version/tag/digest, client support with managed
Spring Boot stack, upstream source/license/compatibility and image
scan checked, bounded local storage/heap, topic and retention, restart
behavior, no host/public listener. Prefer existing dependency management,
pin new dependencies under scoped authority, no transitive drift; if
unapproved managed runtime upgrade or different broker necessary, stop.
Record next available ADR number and links (do not overwrite existing
ADRs), accepted by D011-4, not a production topology. Validate DB grants,
network separation, service startup resource budget and deadlines at C0.
Add six private logical DBs to the appropriate nonfinancial sandbox
cluster(s) with separate grants, not six new physical clusters by default.
Do not redesign financial DR or alter existing authorized financial DB set.

## Architecture and local consistency

Owner boundaries are in scope; actual dependency graph documented edge
by edge with sync deadline / async fact. In particular:

- S08 receives external partner data, authenticates/maps/dedups, proposes
  to S13, never writes canonical catalog, calculates odds or opens offers.
- S11 generates immutable model/evaluation input; S12 pure pricing rules
  and immutable full-batch price snapshots; S13 owns operator instructions,
  follow/locks/main selection and orchestrates durable idempotent steps.
- S14 owns effective display availability and published version, checks
  dependencies, includes coherent selection generations and expires stale
  data, consumes lifecycle/owner changes after RB-7. S35 consumes sanitized
  scoped messages, builds consistent query+cursor/replay storage. API
  gateway only routes and authenticates; WS gateway delivers replay and
  connection state, no domain writes or DB access across owners.
- Cross-service calls authenticated with explicit scope and deadlines;
  no interservice Maven dependency (other than approved shared structural
  modules); no service DTO projection imported into another service.
- Every DB migration/versioned contract additive; preserve existing
  synthetic state/receipts and historical facts. Use application role grants
  and tests proving foreign DB refusal, S12 real physical boundaries,
  positive/controlled-negative ArchUnit rules for all profiles, registered
  packages and deployables. New plain JDBC with explicit transactions;
  no ORM creeping into JDBC services or financial dependencies.
- Define actual OpenAPI/service wire schemas and event JSON Schemas, WS
  contract, provider examples, errors and compatibility; contract tests
  must exercise runtime. Existing platform error/transport/auth conventions
  win over cosmetic example path choices; register final path decisions.
- Ensure all new write paths use strict request size, collection/scale,
  deadline and response limits with negative tests. Gateway limits do not
  replace owner limits; enforce stream frame, quota, retention and backlog.
  No security/memory exception for trusted providers. Synthetic policy
  limits named in policy config, versioned and tested, not real house rules.

## Testing and review cadence

Checkpoint: read/inventory -> test first where appropriate -> minimal coherent
implementation -> formatter preflight -> targeted tests with actual Docker/
Postgres/Kafka/processes as relevant -> independent review -> fix and re-review
blocking changes -> update tasks/evidence -> commit through normal hooks.
Review risk/math separately before exposing prices, and final architecture,
math, security/recovery and operator reviewers (fresh independent sessions).
A review that reads code is not certification. Never claim an unreviewed
fix was independently reviewed. Include exact reviewer scope, issue
severity, disposition, test and commit. Review notes may be committed in a
checkpoint before final checks; keep no evidence-only commit after exact-head
gate without rerun.

Avoid another 25-minute format failure: use scripts/format.sh (inspect
and use Windows-friendly wrapper if needed), check Spotless on **all changed
modules** early and root formatter check/preflight before long gate.
Run focused compile/tests for the changed module and dependent tests via
repo containerized tooling before expensive full checks; Maven filters
are diagnostic only, never substitutes for required complete tests. Use
current instructions for actual wrapper names, shell and container mounts.
Do not hand-insert formatter changes by line number without inspecting
actual scope. For tests like race/recovery timeout, investigate real reports,
dependency health and deterministic synchronization; do not merely extend
timeouts/retry until green. Do not run heavy gate jobs in parallel.
Existing pre-commit hooks may run full local gate; do not disable. Only
make coherent necessary commits, not needless microcommits.

Quality gates: inspect scripts/check-local.sh and scripts/check-images.sh,
scripts/push-checked.ps1 / .sh; use actual PowerShell wrappers or existing
Git Bash/WSL shell if required. Run the complete local and image gates
serially on exact final clean local HEAD. Run all tests without skips,
Trivy policy (no fixable HIGH/CRITICAL, no secrets), SBOM, existing four-DB
coordinated DR, all prior financial/catalog restore/drain tests and expanded
new-service restore/rebuild/real current-boot drain and isolation. Keep logs
under ignored .artifacts/spec011 with measured totals/exits and exact SHA
and tree; no fake gate evidence. Do not execute push-checked (publishes).
No approvals/gate weakening, CVE suppressions, --no-verify, changing
managed versions or deleting unrelated containers. If a new scan failure
requires a dependency version outside authority, report separately and stop.

## Progress and failure rules

Create evidence/progress.md, c0-baseline.md, c1-rb7.md, checkpoint evidence,
acceptance.md, final-reviews.md, gate-evidence.md, runbook and contract
documents as work progresses. The evidence stub is not a passing result.
Before context compaction or stop, persist current commit, Git status,
completed tasks, exact commands/results, relevant failure logs, findings,
authorization and next task. Read journal + scope + tasks + diff after
resume; no rerunning completed checkpoint without cause. No tests that
only assert mocked success in place of actual acceptance.

On reproducible allowed failure: at most two targeted correction/retest
cycles of the same cause; if unresolved or memory exhaustion/critical low
memory, external scans/download failure, permission denial, unresolved
material decision or blocking security/recovery/math issue, preserve
evidence/changes and stop. Do not launch unbounded tasks or power/Docker
resource changes. Clean only project-owned containers/temporary resources
created by this run; no volume delete without explicit safe project scope.
Final gate tasks can be evidenced outside commit to avoid paradox, as in
Spec 010. Local HEAD and remote status reported, no remote change.

## Deliverables

Registered eight deployables, six private databases, migration ownership,
service cards, scoped versioned contracts, approved broker ADR and
event topology, actual tests, Grafana dashboards/metrics and operator
runbook docs/operations/odds-pricing-realtime.md. Update owner roadmap,
implementation status, release register only when evidence warrants, and
accepted architecture/service registry without redesign. End handoff in
English. No G3/G6, production, actual wager or real-money approval.
