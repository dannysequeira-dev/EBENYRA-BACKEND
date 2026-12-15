# ADR-026 — Language-neutral modular architecture for Rich DDD services

- Status: accepted target architecture (owner direction); migration implemented on branch
  `refactor/adr-026-modular-architecture` (spec 008), pending owner review and merge
- Date: 2026-12-10
- Owner: Danny Sequeira
- Affects: all ADR-018 Rich DDD + Hexagonal services, shared libraries and architecture gates
- Related: ADR-002, ADR-006, ADR-013 through ADR-020, ADR-021 through ADR-025

## Context

ADR-018 established a service-specific architecture profile and dependency checks. Its Java
implementation uses package boundaries in a single service artifact. The owner now requires
physical build/module boundaries for the full Rich DDD + Hexagonal profile, semantic packages,
explicit inbound and outbound contracts, separate persistence and transport representations, and
reusable but business-neutral infrastructure. The reference food-ordering project illustrates the
layout, not a source of EBENYRA business rules, dependencies or production guarantees.

The audited baseline is `main` at `3d9da04eb8c6e462a74b2536994b061ef62ed716` (PR #5 merged).
The root Maven reactor contains Wallet, Ledger, Transactions, Reconciliation, Recovery Control,
`libs/money`, `libs/platform`, the service parent, architecture tests and financial E2E tests.
The service parent currently inherits infrastructure dependencies and Boot packaging into each
service. The existing ArchUnit gate checks package rules and refuses nested service modules.
Both mechanisms need a deliberate migration, not a bypass.

## Options

1. Retain package-only separation for all profiles: rejected for Rich DDD.
2. Require identical Java/Maven structure for every service: rejected; profile and runtime differ.
3. Require equivalent physical module boundaries for Rich DDD, adapted to the approved language,
   while retaining the other ADR-018 profiles: chosen.

## Decision

- Preserve all profile assignments in [ADR-018](ADR-018-architecture-patterns.md) and ADR-020.
  The machine-readable [service registry](../architecture/service-profiles.json) mirrors them.
  Rich DDD (also called Full DDD) uses the new layout. Moderate/Light DDD, Functional Core,
  Simplified/CQRS/Orchestration and Infrastructure-oriented profiles retain their existing
  requirements. No service changes profile without a superseding ADR.
- Adopt the normative [modular service standard](../engineering/modular-service-architecture.md).
  It separates application (inbound transport), container (composition root), dataaccess,
  messaging, domain-service (use cases and contracts), and domain-core (pure decisions). Add an
  independent outbound integration adapter boundary where required; omit unused adapters.
- This decision is language-neutral. ADR-013 still governs the approved runtime: Java 25,
  Spring Boot 4.1.3 and Maven. [ADR-027](ADR-027-service-persistence-strategy.md) separately
  governs approved JDBC and ORM-first persistence; do not change persistence technology in this
  structural migration. No new language, broker or storage engine is adopted by this ADR.
  A future language adoption requires its own ADR and equivalent enforced dependency boundaries.
- For Rich DDD only, supersede ADR-018 decisions 1, 5, 6 and 8 **as to physical packaging,
  wiring, inbound contracts and representation boundaries**. Use small pure shared domain and
  application modules, not a technical platform dependency in the core; expose an explicit
  application-service contract and implementation; place ports under `domain.service.ports`;
  map persisted and external message representations separately from domain entities/events.
  Framework-free constructor wiring remains preferred. Minimal Spring DI stereotypes may be
  used in Java domain-service, not in domain-core, and must not replace explicit unit-of-work
  semantics. This exception does not relax the other profiles' existing purity rules.
- Retain ADR-018 decision 4 (`UnitOfWork`), decision 7 (SQL concurrency), Amendment 1 (domain
  purity and recorded multi-aggregate transactions), all financial consistency boundaries,
  recovery and admission rules, and every compatibility surface. No generic repository `save`
  is required; preserve explicit conditional writes. No remote call or broker publish in a
  local database transaction. Do not change existing wire/storage formats in a layout refactor.
- Put reusable domain primitives and pure application contracts under `common`, technical
  mechanisms under `infrastructure`, and interoperable versioned schemas under `contracts`
  as needed. Inventory and migrate `libs/money` and `libs/platform` rather than creating
  parallel implementations. No shared module may import a service, business state machine,
  service-specific exception or another service's data model. Shared libraries are local code,
  not shared databases or new deployables.
- Retain ADR-015: transactional outbox facts are retained, not published, until a real consumer
  and approved broker integration exist. Saga semantics remain with their owning service;
  shared saga/outbox/inbox code supplies generic mechanisms only. Do not manufacture a new
  event, saga, inbox or dependency solely to populate a module.
- Suspend functional expansion until the [migration handoff](../delivery/architecture-migration.md)
  is completed. All new Rich DDD services must use the target layout at their first materialization.
  Only the three explicitly registered existing Rich services may use the legacy layout during
  migration. Change architecture gates alongside each migration; never disable them. The current
  gates remain mandatory until equivalent or stricter replacement rules are verified.

  *Status note (2026-12-14, spec 008):* on the migration branch Wallet, Ledger and Transactions are
  modular and the legacy allowance has been removed. This holds on `main` only after the branch is
  merged.

## Evidence and limits

Repository ADRs, service cards, Maven reactor and current source layout were reviewed at the
baseline above. The owner's reference project was inspected for structural examples. No
performance benchmark, code migration, broker deployment, local Docker gate or production
validation is claimed by this documentation decision. G3/G6 and the existing release blockers
remain open until their accountable owners accept actual evidence.

## Consequences, risks and rollback

More internal build artifacts make dependencies and ownership visible. Build configuration,
resource discovery, executable image assembly, test classpaths and package-sensitive
serialization may regress if migrated carelessly. Characterize and test these boundaries first;
keep one service deployable and one private database. Migrate one service per bounded checkpoint.
Revert a structural migration against the same data and wire formats if a gate fails; do not
relax financial, recovery, security or local delivery guarantees to achieve a passing build.

## Approval

Owner approved the architecture direction and requested repository governance updates on
2026-12-10. The migration itself requires the separately approved scoped spec, plan and tasks
under the constitution. This record is not a G3/G6 approval, deployment authorization, or an
approval of new languages or runtime dependencies.

## Path note (2026-12-14, spec 008)

The context and decision above name the paths of the audited baseline. On the migration branch `libs/money` is
`common/java/common-domain`, and `libs/platform` is split between `common/java/` (`common-domain`,
`common-application`, `common-recovery-trust`) and `infrastructure/` (`platform`, `dataaccess`, `outbox`,
`recovery-admission`). See the [type mapping](../../specs/008-adr-026-modular-migration/evidence/c2-shared-modules.md).
