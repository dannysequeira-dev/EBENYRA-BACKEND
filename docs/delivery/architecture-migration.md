# Architecture migration handoff — ADR-026

Update (2026-12-23): the migration is merged (PR #9, `0d6f367`). The status below is historical. The owner approved
[Spec 010](../../specs/010-sports-events-markets/scope.md) as the next functional slice.

Status (2026-12-15): the structural migration is implemented on branch `refactor/adr-026-modular-architecture`
([spec 008](../../specs/008-adr-026-modular-migration/spec.md), checkpoints C0 to C9 and the C10 corrections of
Amendment 1) and is pending owner review and merge. It is not a G3/G6 sign-off and no benchmark, deployment or production claim is made. Functional expansion stays
paused until the owner accepts the migration. Acceptance evidence still open is listed in the
[tasks](../../specs/008-adr-026-modular-migration/tasks.md) and in
[c9-acceptance](../../specs/008-adr-026-modular-migration/evidence/c9-acceptance.md).

## How to read this handoff now

The sections below, from "Source of truth and scope" on, are the instructions as they were given before the migration.
They are kept as the record that the work is reviewed against: `libs/` paths, "current" wording and the Procedure refer
to the baseline, not to the present tree. The invariants under "Required invariants and evidence" still apply.

| Materialized service | State on the branch |
|---|---|
| S24 Wallet | Modular Rich: domain-core, domain-service, application, dataaccess, container |
| S28 Ledger | Modular Rich, same modules |
| S25 Transactions | Modular Rich, same modules plus integration |
| S29 Reconciliation | Moderate profile, single module, package layout; imports moved to the new shared modules |
| Recovery Control | Moderate profile, single module, package layout; independent trust boundary kept |

`libs/money` and `libs/platform` were replaced by three modules under `common/java/` and four under `infrastructure/`
([module graph](../engineering/modular-service-architecture.md#materialized-layout-spec-008),
[type mapping](../../specs/008-adr-026-modular-migration/evidence/c2-shared-modules.md)). The legacy Rich allowance is
removed from the gate. Progress, gate results and rollback are in
[implementation progress](implementation-progress.md#spec-008-adr-026-modular-migration-2026-12-13-to-2026-12-14).

## Source of truth and scope

Read `CLAUDE.md`, the constitution, ADR-026, ADR-018 (including Amendment 1), ADR-013 to
ADR-016, the relevant service cards and the applicable financial/recovery ADRs. Read the
[modular service standard](../engineering/modular-service-architecture.md) and
[service registry](../architecture/service-profiles.json). The baseline inspected for this
handoff is `main` at `3d9da04eb8c6e462a74b2536994b061ef62ed716` (PR #5 merged); re-inventory
current HEAD before implementing and do not overwrite newer work. The current runtime is Java,
not a mandate to use Java in every future approved technology.

| Materialized service | Current ADR profile | Target |
|---|---|---|
| S24 Wallet | Rich DDD + Hexagonal | Modular Rich, reference implementation |
| S28 Ledger | Rich DDD + Hexagonal | Modular Rich |
| S25 Transactions | Rich DDD + Hexagonal | Modular Rich |
| S29 Reconciliation | Moderate DDD + Hexagonal | Preserve profile-native layout |
| Recovery Control | Moderate DDD + Hexagonal (ADR-020) | Preserve profile-native layout and independent trust boundary |

All other logical services keep their recorded profiles; do not materialize planned services,
new brokers, new languages, ORM adoption or placeholder modules in this migration. ADR-027's
five ORM-first services are future materializations, not part of this migration. Existing moderate services
may need narrow package/import updates to consume reorganized shared libraries; no promotion to
Rich and no unrelated refactor. No Wiki, frontend, feature work, runtime swap, new database,
message contract change, or change to product scope. The reference ZIP is illustrative only:
never copy its service-specific Kafka dependency, ORM choices or financial semantics.

## Procedure

1. **Inventory and baseline.** Use repo-reader/Explore for bounded discovery, architect (Opus)
   for the plan, and security-reviewer/risk-reviewer for money and recovery. Inventory effective
   POMs, transitive dependencies, package roles, shared symbols, resources, Dockerfiles, local
   scripts, tests, artifact coordinates, recovery contracts and prior evidence. Capture real
   baseline gate results and characterization tests. Stop if HEAD, service cards, registry or
   accepted ADRs disagree; resolve explicitly. Do not silently change the profile or runtime.
2. **Scoped spec and plan.** Prepare the next available spec/plan/tasks under `specs/` using the
   constitution. Include file/module moves, dependency graph, migration ordering, exception
   ledger, compatibility surfaces, tests, review owners and rollback. Obtain scoped approval
   before changing production code. Use `service-architecture-migration`, `ddd-hexagonal`,
   `architecture-testing`, `java-spring`, `distributed-architecture`, `financial-integrity`,
   `saga-outbox-inbox`, `quality-gates`, `docker-platform` and relevant adapter skills.
3. **Shared libraries and checks.** Classify each existing `libs/money` and `libs/platform` type
   as pure domain, pure application contract or technical mechanism; do not duplicate it. Plan
   dependency-compatible moves and removal of obsolete bridges. Keep shared trust/admission and
   canonical statement behavior unchanged. Extend gate discovery to understand explicit service
   profiles and nested modules, registry/ADR consistency, actual reactor artifacts, dependency
   allow lists, package structure, current legacy scope, and shared code rules. Add controlled
   violations and compliant fixtures. Keep existing non-Rich and financial rules enforced.
4. **Wallet reference.** Split the existing service into only the applicable physical modules.
   Use separate application contracts/implementations and DTOs, persistence rows/mappers and
   explicit SQL adapters. Keep all locks, guards, idempotency, receipts, outbox facts and restore
   semantics. Move configuration/resources and ensure container-only executable assembly, Docker
   build and test classpaths. Characterize and review actual behavior; do not add broker publishing.
5. **Ledger then Transactions.** Repeat one bounded service checkpoint at a time. Preserve
   append-only journal semantics and exact money. Keep persisted saga state/step graph, admission,
   `UnitOfWork`, stable command/derived keys and both ADR-018 recorded multi-aggregate transaction
   exceptions. No remote call inside a transaction; no new Saga framework replacing existing logic.
   Keep Reconciliation and Recovery Control's profile and all special scheduling/trust boundaries.
6. **Final integration.** Remove temporary layout allowances only after each service proves its
   target. Update all registries, build and container paths, gate discovery and documentation to
   actual state. Remove obsolete code and bridge dependencies safely. Independently review
   architecture, finance, recovery and security; run local and image/DR gates on the exact final
   commit. Record actual evidence, open issues and rollback. Resume functional expansion only
   after owner review of the completed migration; no real-money or production claim.

The registry records the machine-readable layout of each materialized service in `layout_state`
(spec 008). The audit-time field and the legacy Rich allowance were removed at checkpoint C8: every
materialized Rich service is modular.

## Required invariants and evidence

- Existing API paths, statuses/error codes, schema/migration history, persisted enum values,
  amount formats, stable IDs, intent and request hashes, downstream keys, receipts, outbox names,
  versions/payloads, signed statement bytes, signature verification, leases, epochs, watermarks,
  trust boundaries, scopes, locks, retry behavior and metric/alert labels are compatibility
  surfaces. Characterize before moving. Do not rename type identifiers used in stored data.
- Preserve one writer and private DB/credentials/migrations/backups/restore per service; the
  Recovery Control separate cluster and signing/approval separation remain intact. Keep
  routine reconciliation's restriction away from recovery code. Preserve fail-closed admission,
  database guards, audit evidence, compensation/replay, unknown outcomes and recovery refusal
  codes. Do not convert the materialized JDBC services to JPA or replace explicit conditional SQL
  with generic writes. ADR-027 governs persistence for future services only in this handoff.
- Prove positive and negative architecture cases: no framework or technical port in core;
  no adapter or driver in domain-service; inbound calls an interface, not concrete implementation;
  no adapter-to-adapter dependency; separate persisted/message types and mappers; only container
  assembles the runtime; no cross-service or shared-to-service import; no cycles; complete
  registration, nested-module and source/class discovery; no vacuous rules. Preserve all current
  specialized architecture rules and test that deliberately broken examples fail.
- Run the repository's real local Docker gate (`sh scripts/check-local.sh`) before each commit
  and its image gate (`sh scripts/check-images.sh`, run by `sh scripts/push-checked.sh` before a push), including the synthetic financial
  E2E, concurrency, fault-injection, restart, DB guarantees, isolated restore and coordinated
  DR drills. Never bypass hooks; use checked pulls. Preserve lint, compiler, dependency, secret,
  image scan and SBOM requirements. No GitHub Actions. Record commands, exact commit SHA, counts,
  failures, independent review findings and resolved/open risks; never report unrun tests as green.
- ADR-019 through ADR-025 and the [release blockers](release-blockers.md) remain authoritative.
  G3/G6, independent anchor/production custody and all documented incomplete evidence stay open
  until separately proven. A structural gate is not financial or production authorization.

## Completion and rollback

A service is migrated only when its dependency graph and real tests pass, its image boots and
recovery behavior is proven, and independent review accepts the bounded change. Keep each
checkpoint revertible against unchanged database and wire formats. Stop on any semantic
regression or missing evidence; revert the bounded change rather than weakening a test. Keep
`implementation-progress.md` accurate. Report new work in English; preserve the prior history.
