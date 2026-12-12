---
name: service-architecture-migration
description: Plan, implement or review an explicitly approved EBENYRA structural migration to ADR-026, including shared-library changes, service-module boundaries and architecture gate evolution. Use before migrating any existing Rich DDD service or updating its build and deployment paths.
---

# service-architecture-migration

Read [ADR-026](../../../docs/adr/ADR-026-modular-service-architecture.md),
[the modular standard](../../../docs/engineering/modular-service-architecture.md),
[the registry](../../../docs/architecture/service-profiles.json) and
[the migration handoff](../../../docs/delivery/architecture-migration.md). Also read the service
card, ADR-018 and relevant financial/recovery ADRs. Treat the handoff as a plan input, not blanket
implementation approval.

1. Inventory current HEAD and effective dependency graphs; verify profile/runtime against ADRs.
   Delegate inventory to repo-reader, plan and review to architect, and approved implementation
   to backend-implementer. Obtain scoped spec/plan/tasks approval before code changes.
2. Freeze feature work. Use the audited legacy allowlist only during migration. Start Wallet,
   then Ledger and Transactions; keep Reconciliation/Recovery Control moderate. Never create
   planned services or change runtime, storage, wire contracts or product rules as part of this work.
3. Classify shared code and separate pure primitives/contracts from technical infrastructure.
   Preserve all monetary, hash, signature, authorization, recovery and concurrency semantics.
4. Migrate one service/checkpoint at a time. Verify module graph, effective/transitive POMs,
   artifact/entry point, resources, Docker paths, architecture and integration test discovery.
   Change the gate with the migration and add positive/controlled-negative fixtures; never exempt
   a violation, disable an existing rule, or allow a test to pass without inspecting classes.
5. Run real local and image/DR gates via existing hooks, preserve independent review and record
   exact evidence in `docs/delivery/implementation-progress.md`. Stop on a regression; revert
   the bounded change. Do not claim G3/G6 or merge without required owner review.

Use `ddd-hexagonal`, `architecture-testing`, `financial-integrity`, `saga-outbox-inbox`,
`java-spring`, `quality-gates` and other approved language/adapter skills as applicable. All
repository artifacts and technical evidence are in English.
