# ADR register

A decision is accepted only where a linked record says so, and only for the scope it states. Every
other ID remains open.

| Record | Status |
|---|---|
| [ADR-002](ADR-002-financial-coordination.md) | accepted for the synthetic money scope; wager, exposure and RG coordination open |
| [ADR-006](ADR-006-money.md) | accepted for synthetic `XTS`; payoff rounding and real currencies open |
| [ADR-013](ADR-013-runtime.md) | accepted: Java 25, Spring Boot 4.1.3, Maven |
| [ADR-014](ADR-014-data.md) | accepted: private PostgreSQL 18 database per service |
| [ADR-015](ADR-015-transport.md) | accepted: HTTP/JSON and outbox; broker not yet deployed |
| [ADR-016](ADR-016-platform.md) | accepted for local containers and telemetry; hosting and CI/CD deferred |
| [ADR-017](ADR-017-accounting.md) | accepted for the synthetic sandbox only; finance review pending |
| [ADR-018](ADR-018-architecture-patterns.md) | accepted: architecture profile per service, hexagonal rules and ArchUnit gate; amended 2026-11-30; Rich layout decisions superseded by ADR-026 |
| [ADR-019](ADR-019-recovery-architecture.md) | accepted for implementation: recovery after independent database restore; partly implemented (see its status table); ADR-020 changes where the M5 state is held |
| [ADR-020](ADR-020-recovery-control-plane.md) | accepted for implementation: external recovery control plane with two-of-two signing; only the skeleton and trust registry exist |
| [ADR-024](ADR-024-unfinished-operation-recovery.md) | accepted for development implementation by owner mandate of 2026-12-08, not G3 approval: recovery of operations that were unfinished at the checkpoint; slice H1-A only |
| [ADR-026](ADR-026-modular-service-architecture.md) | accepted target: language-neutral modular Rich DDD; migration implemented on the spec 008 branch, pending owner review and merge; ADR-013 runtime and ADR-018 profiles unchanged |
| [ADR-027](ADR-027-service-persistence-strategy.md) | accepted direction: bounded ORM-first/hybrid services; JDBC elsewhere; partially supersedes ADR-013 persistence only; implementation pending |
| [ADR-028](ADR-028-catalog-fact-transport.md) | accepted for sandbox and local gates; sandbox broker disabled until its enabling conditions are met |
| [ADR-001](ADR-001-identity-realms-and-privacy.md) | accepted for development by owner mandate of 2026-12-30: one player identity realm per tenant, one platform staff realm |
| [ADR-008](ADR-008-tenant-isolation.md) | accepted for development by owner mandate of 2026-12-30: logical tenant isolation of the identity services |
| [ADR-010](ADR-010-authorization-freshness.md) | accepted for development by owner mandate of 2026-12-30: identity and authorization freshness targets only; other thresholds stay open |
| [ADR-011](ADR-011-identity-data-retention.md) | accepted for development by owner mandate of 2026-12-30: classification of identity data, synthetic only; periods open |
| [ADR-029](ADR-029-authentication-technology.md) | accepted for development by owner mandate of 2026-12-30: authentication technology of S02 |
| [ADR-030](ADR-030-sessions-and-delegated-context.md) | accepted for development by owner mandate of 2026-12-30: opaque sessions and signed delegated contexts |
| [ADR-031](ADR-031-workload-and-integration-trust.md) | accepted for development by owner mandate of 2026-12-30: edge authentication, workload and integration trust |
| [ADR-032](ADR-032-identity-recovery.md) | accepted for development by owner mandate of 2026-12-30: recovery of identity, tenancy and accounts |

An accepted record is not rewritten. A clarification or narrowing is added to it as a dated
amendment that says what it changes, and the record's status names it. A different decision needs a
superseding ADR.

Sources: 03 §14 and proposed engineering additions. Resolve affected decisions before implementation.

| ID | Decision |
|---|---|
| ADR-001 | Multi-book identity sharing and privacy |
| ADR-002 | Separate Wallet/Ledger DB recovery, Wager/Transactions/Exposure/RG coordination, fencing and compensation |
| ADR-003 | Official source authority per sport/book, including manual |
| ADR-004 | Initial bet types and portable payoff |
| ADR-005 | Jurisdictions, hard caps and approval |
| ADR-006 | Currency, conversion, minor units and rounding |
| ADR-007 | Resettlement reversal after withdrawal |
| ADR-008 | Tenant isolation and B2B hosting/distribution |
| ADR-009 | Provider adapter instance boundaries |
| ADR-010 | SLO, lag, freshness and acceptance thresholds |
| ADR-011 | Privacy, retention and pseudonymization |
| ADR-012 | B2B versioning, licensing and support |
| ADR-013 | Proposed: languages, runtimes, frameworks |
| ADR-014 | Proposed: private database engines and isolation |
| ADR-015 | Proposed: broker, transport and contracts |
| ADR-016 | Proposed: cloud, observability and CI/CD |
| ADR-017 | Proposed: chart of accounts, exact monetary precision and accounting rules |
| ADR-018 | Architecture pattern per service and its enforcement |
| ADR-019 | Financial recovery after independent database restore |
| ADR-020 | External recovery control plane |
| ADR-021 | Governed quarantine lift (approved by the owner 2026-12-09, implemented at development level) |
| ADR-022 | Recovery scope coverage (proposed, not approved) |
| ADR-023 | Watermark regression and trust anchor (part 1 implemented; anchor architecture approved by the owner 2026-12-08, development implementation with a sandbox adapter that is not an independent anchor) |
| ADR-024 | Recovery of unfinished operations after a restore (accepted for development implementation, not G3 approval) |
| ADR-025 | Scheduled routine reconciliation (approved by the owner 2026-12-08, development implementation) |
| ADR-026 | Language-neutral modular Rich DDD architecture and migration governance |
| ADR-027 | Persistence policy by service; ORM-first/hybrid allowlist and JDBC default |

ADR format: status, date, owner, context, affected S/D IDs, options, evidence, decision, consequences, risks, rollback, approval. Source 02 §8.3 vs 03 §4.2 conflict is recorded in ADR-002 scope. No ADR is implicitly approved by its existence.

## Owner approval and tooling

See [recorded approval](../delivery/owner-approval.md) and [Docker platform](../engineering/container-platform.md). Approved baseline and permission to start are recorded; remaining technical evidence and unspecified decisions are not deemed resolved.
