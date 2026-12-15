---
name: service-architecture-migration
description: Plan, implement or review an explicitly approved EBENYRA structural migration or the first materialization of a Rich service under ADR-026. The Wallet, Ledger and Transactions migration is complete (spec 008); use this skill for a future migration, a new Rich service or a layout/build change.
---

# service-architecture-migration

State: the ADR-026 migration of Wallet, Ledger and Transactions is implemented on the spec 008 branch
and awaits owner review and merge; the legacy Rich layout allowance and `libs/` no longer exist, and
Reconciliation and Recovery Control keep their moderate, package-native profile. Do not use this skill
to resume that migration. Use it when a different structural change is approved: a new Rich service,
a profile or module change, a shared-module change, or a build, Docker or gate path change.

Read [ADR-026](../../../docs/adr/ADR-026-modular-service-architecture.md),
[the modular standard](../../../docs/engineering/modular-service-architecture.md),
[the registry](../../../docs/architecture/service-profiles.json),
[spec 008](../../../specs/008-adr-026-modular-migration/spec.md) (decisions, exception ledger, evidence)
and [the migration handoff](../../../docs/delivery/architecture-migration.md) (its procedure is the
record of how the first migration was done, not blanket approval). Also read the service card, ADR-018,
ADR-027 and relevant financial/recovery ADRs.

1. Inventory current HEAD and effective dependency graphs; verify profile/runtime against ADRs.
   Delegate inventory to repo-reader, plan and review to architect, and approved implementation
   to backend-implementer. Obtain scoped spec/plan/tasks approval before code changes; stop and
   ask the owner for any material change or schema change.
2. Freeze feature work while the owner has not accepted the migration. A new Rich service uses the
   modular layout from its first materialization; there is no legacy allowance. Never create planned
   services or change runtime, storage, wire contracts or product rules as part of a structural task.
3. Classify shared code: pure primitives and contracts go to `common/java/*`, technical mechanisms to
   `infrastructure/*/java`; never to a service-owned or business concept. Preserve all monetary,
   hash, signature, authorization, recovery and concurrency semantics.
4. Migrate one service or checkpoint at a time, characterization first (HTTP, persisted, bean, meter,
   migration checksum and fingerprint goldens). Verify module graph, effective/transitive POMs,
   parents (`build/pure-parent`, `services/parent`), artifact/entry point, resources, Docker paths,
   architecture and integration test discovery. Change the gate with the migration and add
   positive and controlled-negative fixtures; never exempt a violation, disable a rule, or let a
   test pass without inspecting classes.
5. Run real local and image/DR gates via the existing hooks, preserve independent review and record
   exact evidence in `docs/delivery/implementation-progress.md` and the spec's `evidence/`. Stop on a
   regression and revert the bounded change. Do not claim G3/G6 or merge without owner review.

Use `ddd-hexagonal`, `architecture-testing`, `financial-integrity`, `saga-outbox-inbox`,
`java-spring`, `quality-gates` and other approved language/adapter skills as applicable. All
repository artifacts and technical evidence are in English.
