# Plan 008: ADR-026 modular architecture migration

Status: **approved by the owner on 2026-12-13**. See [spec.md](spec.md) and [tasks.md](tasks.md).

Status note (2026-12-15): C0 to C9 are implemented and the C10 corrections of
[Amendment 1](spec.md#amendment-1-2026-12-15-final-acceptance-corrections) are in
[tasks](tasks.md). The sections below are the plan as approved: "Current state" is the baseline inventory, and
the gate list, parents and module names are the intent. Where they differ from the result, the
[modular standard](../../docs/engineering/modular-service-architecture.md#materialized-layout-spec-008) and
[architecture testing](../../docs/engineering/architecture-testing.md) describe the implemented state. Known
differences: the parents are `build/pure-parent` (common, domain-core, domain-service), `services/parent` (executables,
declaring only the eight shared runtime starters) and the root POM (adapter libraries), each executable declaring its own
infrastructure modules; and the fenced-service rule is an allow list of `UnitOfWork` entry points, not a ban of two
methods.

## Stack

Unchanged: Java 25 LTS, Spring Boot 4.1.3, Maven, PostgreSQL, Flyway, `JdbcClient` (ADR-013, ADR-027).

## Current state (inventory at the baseline)

- Reactor: `libs/money`, `libs/platform`, `services/parent`, five single-module services,
  `tests/architecture`, `tests/financial-e2e`.
- Every service inherits Spring Web, JDBC, Flyway, Actuator and OpenTelemetry from `services/parent`.
- The gate selects `adapter.in/out`, `application.port` and `config`, reads only
  `services/*/src/main/java` and refuses nested POMs.
- Found defect: `routineSchedulingNeverReachesRecovery` selects `schedule` packages only, so it is
  vacuous for Transactions (`adapter.in.scheduling`). Fixed in the gate checkpoint with a fixture.
- `JdbcIntentDecisions` depends on `HttpStatus` and `HttpErrors`; the dataaccess module must not.
- Application services are concrete classes; controllers import some domain types; some adapters
  return domain records without a persisted representation.

## Target shared modules

| Module (artifactId `ebenyra-...`) | Content | May depend on |
|---|---|---|
| `common/java/common-domain` | `money` (Money, CurrencyUnit, MoneyException), `exceptions` (Problem, ErrorKind), `valueobjects` (Scope), `identity` (Digests, DerivedId, RequestHash) | Java only |
| `common/java/common-application` | `ports`: UnitOfWork, OutboxWriter, IdempotentCommands, AdmissionGate, AdmissionMode, Actor | common-domain |
| `common/java/common-recovery-trust` | CanonicalStatement, SignedStatements, LeaseStatement, LiftStatements, LiftVerifier, ReopeningVerifier, RecoveryTrust, RecoveryApproval, ApprovalWindow, StatementTimes, FenceTimeouts | common-domain |
| `infrastructure/platform/java` | Caller, CallerPolicy, ServiceAuthFilter/Properties, TransportPolicy/Properties, ApiError, ApiExceptionHandler, HttpErrors, StrictJsonCustomizer, CorrelationFilter, PlatformAutoConfiguration | common-domain, common-application |
| `infrastructure/dataaccess/java` | SpringUnitOfWork, CommandReceipts | common-application, common-domain |
| `infrastructure/outbox/java` | Outbox and its auto-configuration | common modules, platform (E3) |
| `infrastructure/recovery-admission/java` | fence configuration, coordinator, monitor, metrics, properties, gate database, lease client, admission gate and view, epoch header filter, FenceLease, GateView, LeaseSource | common modules, recovery-trust, platform (E3) |

The final module for each shared type is verified during T2; a type that does not fit its module's
allowed dependencies is moved, not excepted. The registered bean set per service must not change: a
context bean-inventory test is written first.

## Target Rich service modules

`services/<service>/{<service>-domain/{<service>-domain-core,<service>-domain-service},
<service>-application,<service>-dataaccess,<service>-container}`, plus
`transactions-integration` for Transactions (HttpSagaSteps, HttpRecoveryEvidence, HttpOwnerReceipts,
UnavailableProtectionGuard, MicrometerMoneyMetrics). Packages follow the modular standard. Entry
point `com.ebenyra.<service>.container.<Service>Application` with `main` and `builder` and the same
`spring.config.name`. Flyway files move byte-identical into the container module.

Allowed internal dependencies are those of the standard's matrix. Domain-core uses only common-domain.
Domain-service uses its core, common-domain, common-application, and (Transactions only)
common-recovery-trust. ADR-018 A1.1 stays as narrowed by ADR-026: UnitOfWork, OutboxWriter,
IdempotentCommands, AdmissionGate and AdmissionMode are forbidden in **domain-core**. Domain-service
uses these application contracts to orchestrate existing use cases and explicit transaction
boundaries. No technical implementation enters either domain module.

## Architecture gate evolution

1. Registry `service-profiles.json` gains `layout_state` and per-unit `modules`; the gate reads the
   reactor recursively and rejects unregistered, missing or out-of-reactor POMs.
2. Narrow parents (pure, domain-service, adapter, container). A module-graph test reads each module's
   resolved transitive dependency list produced by the build and checks it against the matrix; an
   Enforcer `bannedDependencies` rule guards pure and domain modules. Only container modules repackage.
3. New Rich modular rules (core purity, no technical port in core, no driver/protocol/serialization in
   domain-service, controllers use only input ports and DTOs, interface-only ports with separate Impl,
   separate persisted representations, no adapter-to-adapter, semantic packages, ADR-027 persistence
   policy). Existing moderate and specialized rules stay, re-targeted with equal or wider scope.
4. Anti-vacuity: each rule asserts it selected classes where the module has them.
5. Fixtures: one compliant and one violating case per new or changed rule, including a wrong module
   edge, a hidden inherited dependency, a missing registration, an unregistered nested POM, a
   controller calling an Impl or adapter, cross-service and shared-to-service imports, ORM in a JDBC
   service and a legacy layout on a non-allowlisted Rich service.
6. Legacy allowance only for Wallet, Ledger and Transactions, removed one at a time, then removed from
   the gate entirely.
7. The routine scheduling rule selects `schedule` and `scheduling` packages in both the legacy and the
   target layouts, is non-vacuous for Reconciliation and Transactions, follows spec D008-6, and has a
   compliant and a violating fixture. `LiftVerifier` joins the admission list.

## Contracts, security, telemetry

No API, event, schema or configuration-key change. Authentication, scopes, permissions, separation of
duties and recovery trust behaviour are moved, not edited. Metric names and labels are unchanged.

## Failure modes and detection

| Risk | Detection |
|---|---|
| Lost or duplicated Spring bean after wiring change | bean-inventory test, E2E |
| Changed JSON through a DTO or record rename | HTTP goldens, receipt snapshots |
| Changed migration checksum | SHA-256 manifest |
| Widened or split transaction | boundary and abrupt-termination tests, review |
| Rule silently inspecting nothing | anti-vacuity assertions, controlled violations |
| Stale installed artifact satisfying a build | existing provenance check, clean-repository build |

## Test strategy

Characterization (C1) is completed against the original production implementation before any
production code moves; targeted tests during a checkpoint; the full local gate
before every commit; the image gate (smoke, restore drills, coordinated DR, scans, SBOM) for service
checkpoints and the final commit. Heavy gates run serially. Independent reviews: C2 (security: trust and
admission move), C3 (architecture), C4 (security and financial), C5 (financial), C6 (security and
risk), C7 (recovery and security of the moderate-service changes) and the final implementation
(architecture, security, financial).

## Rollback

One commit per checkpoint on one branch. No database, schema or wire change, so `git revert` of a
checkpoint (newest first) restores the previous code against the same data. Nothing is pushed until
the owner authorizes it.
