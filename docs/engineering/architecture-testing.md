# Architecture testing standard

The [ADR-018](../adr/ADR-018-architecture-patterns.md) dependency rules are a mandatory local
quality gate, built with ArchUnit 1.5.1 in the test-only module `tests/architecture`. It runs in
`mvn verify`, so it is part of `sh scripts/check-local.sh`, the Git hooks and the pull script. No
hosted CI/CD is involved.

## ADR-026 state

The gate understands profiles, layout states, nested Maven modules and the module dependency graph
([spec 008](../../specs/008-adr-026-modular-migration/spec.md)). Wallet, Ledger and Transactions are
`modular`; Reconciliation and Recovery Control keep their profile and are `profile-native`. No Rich
service may use a package-only layout (checkpoint C8).
[ADR-026](../adr/ADR-026-modular-service-architecture.md) and
the [modular standard](modular-service-architecture.md) define the Rich target. A separately approved
non-Java runtime requires equivalent build and import graph enforcement, positive and negative
fixtures, and integration into the same local gate.

## Registry, reactor and discovery

The gate reads the [profile registry](../architecture/service-profiles.json) for the services and shared modules that
it judges. Each materialized service or deployable has a `layout_state` and its `modules`; each shared module has a
path, a kind and the package it owns. Some facts are pinned or keyed by name in the gate itself:

- `RegistryTest` pins the profile assignments and the ORM-first services, and `ProductionArchitectureTest` pins the
  list of fenced services.
- The exceptions E1 (`common-recovery-trust` in the domain service) and E2 (`application.metrics`) of spec 008 are keyed
  to the Transactions service name (`ModuleGraph`, `ModularRules`).
- The ordinary saga retry of D008-6 is exempted by the full names of two Transactions classes.

The registry and the reactor must also satisfy these:

- Every materialized Rich service is `modular`, with at least domain-core, domain-service and
  container. Other profiles are `profile-native`, one module of kind `service`. No other
  `layout_state` exists.
- The profile of every service and technical deployable (ADR-018, ADR-020) is pinned in
  `RegistryTest` by id and name, so a registry edit alone cannot reclassify or rename a service.
- The reactor is read recursively from the root POM. A `pom.xml` outside the reactor (anywhere but
  `target`), a registered module the reactor lacks, and an unregistered module fail the gate. Exempt
  are `tests/*`, `build/*`, `services/parent` and aggregators, none of which may hold production
  sources.
- Main source roots come from the reactor. Every registered module has sources, all below the package
  of the module, and its classes are on the classpath of the gate, taken from its own `target`. Every
  class file in the output of a module is below that package too, so a class cannot declare the package
  of another module and be judged as part of it.
- The ORM-first services of ADR-027 (S01, S03, S06, S10, S15) are pinned against the registry.

## Module dependency graph

The root POM binds `maven-dependency-plugin:list` at `process-test-classes`; `ModuleGraphTest` reads
`target/dependencies.txt` of every registered module and fails if one is missing or unreadable. All
scopes are listed; every scope but `test` is judged, so `provided` cannot hide a dependency.

| Module | Internal dependencies | External dependencies |
|---|---|---|
| common-domain | none | none |
| common-application, common-recovery-trust | common-domain | none |
| infrastructure-platform, -dataaccess | common-domain, common-application | any |
| infrastructure-outbox | the two commons, platform | any |
| infrastructure-recovery-admission | the two commons, recovery-trust, platform | any |
| infrastructure-delegated-context | the two commons, platform | any; takes Nimbus; no financial service takes it |
| domain-core | common-domain | none |
| domain-service | own core, common-domain, common-application; recovery-trust in Transactions only | `org.slf4j:slf4j-api` |
| application | own domain modules, commons, infrastructure | not PostgreSQL, Flyway or Hibernate |
| dataaccess, messaging, integration | own domain modules, commons, infrastructure | any |
| container, single-module service | own modules, commons, infrastructure | any |

For every module: no other service's artifact, in any scope; no test jar outside test scope; no ORM
unless the registry makes the service ORM-first and the module is dataaccess, container or the single
service module (ADR-027). Only containers and single-module services take `services/parent`, which
carries the Spring Boot repackage execution and the shared runtime starters (an explicit list in
`ModuleGraph.INHERITED_DEPENDENCIES`). No POM inherits any other dependency from a parent, and none inherits a
`com.ebenyra` module; dependencies that a POM declares in a `<profiles>` element are read and judged like the
others, and no dependency of any POM of the reactor names its group or artifact by a property (`${`) or leaves it out
(`ModuleGraph.coordinateViolations`); an executable declares its infrastructure modules in its own POM, justified per service in
`ModuleGraph.EXECUTABLE_INFRASTRUCTURE`; a dataaccess, application, messaging or integration module declares no
Spring Boot starter. Common, domain-core and domain-service modules take
`build/pure-parent`, whose Enforcer `bannedDependencies` rule also refuses Spring, Jakarta, drivers,
Flyway, Jackson, Micrometer, Hibernate and Kafka, transitively.

`BuildGuards` keeps both plugins in place: only the root POM configures `maven-dependency-plugin`, and
only it and `build/pure-parent` configure `maven-enforcer-plugin`; no POM or `.mvn` file sets a
property that skips or filters them; and the pure parent keeps its ban.

## Rules

Cross-cutting and shared code:

| Rule | Scope |
|---|---|
| Every class belongs to a registered service or shared module; no package cycle; no empty placeholder type; no empty or `package-info`-only source directory | all |
| Common modules depend only on Java and, except common-domain itself, common-domain | `common` |
| No file, reflection or machine API; the type `StandardCharsets` alone of `java.nio` is permitted | common modules |
| No private key, key pair, key store, `javax.crypto`, signing, environment or system property access | common-recovery-trust |
| Shared code depends on no service and declares no type named after a business concept | shared modules |
| Shared remote mechanisms refuse an open transaction | `infrastructure` |
| No service imports another service | services |
| Routine scheduling never reaches incident recovery or `common-recovery-trust` (below) | services |
| Work is scheduled only in scheduling packages | services |
| A fenced service (one that depends on `FenceConfiguration`) uses only this allow list of `UnitOfWork` entry points, matched by full signature (name and parameter types): `admitted`, `admittedWith`, `admittedCall` and `admittedRun` write under admission; `readOnly` and `snapshot` write nothing. Every other method, `required`, `run` and `call` included, called or referenced, any entry point added later and any new overload of an allowed name, is refused with no exception (spec 008, Amendment 1 and its hardening) | Ledger, Reconciliation, Transactions, Wallet |
| Domain-service callers of the Transactions quarantine and restore record mutators must use `BoundRecoveryWrite.admitted` and may call only the read-only entry points of `UnitOfWork` directly. The boundary compares the original incident and epoch with the admitted context before invoking the write. The production gate names the three actual writers and the fixtures prove rejection of the former unbound entry points and of a direct writing call alongside an apparently compliant boundary call | Transactions (quarantine, reassertion, unfinished resolution) |
| A fenced service uses nothing of `org.springframework.transaction` (`TransactionTemplate`, `@Transactional`, `PlatformTransactionManager`, ...) and nothing of `java.lang.reflect`; the shared infrastructure, which the rule does not select, owns both. The one exception is the read of `TransactionSynchronizationManager.isActualTransactionActive`, with which a remote client refuses an open transaction; any other member of that class is refused | Ledger, Reconciliation, Transactions, Wallet |
| ORM follows the registry | services |

Package layout services (profiles other than Rich DDD):

| Rule | Scope |
|---|---|
| `domain` depends only on plain Java, shared primitives and itself: no framework, persistence, messaging, HTTP, serialization, file, network or reflection API, and no technical port | domain |
| `application` depends on no adapter, framework, file or reflection API | application |
| Inbound adapters only call use cases | `adapter.in` |
| Adapters live in a package per kind, and kinds are independent; only the composition root names them | adapters |
| Every top-level outbound adapter class implements a port; every port is implemented by an outbound adapter and used | ports |
| The composition root only wires; the entry point only starts; admission is not decided in the domain; an outbound adapter with an HTTP client refuses an open transaction; every class sits in a layer | service |

Modular Rich services (`ModularRules`, packages below the service root):

| Rule | Scope |
|---|---|
| The core depends only on plain Java, common-domain and itself, so on no technical port | `domain.core` |
| The domain service adds common-application and SLF4J, and common-recovery-trust in Transactions only; no Spring, stereotypes included (D008-7) | `domain.service` |
| No private key, key pair, key store, `javax.crypto`, signing, environment or system property access | `domain` |
| Admission and fence types are not visible to the domain. The domain service states an `AdmissionMode` through the application contracts (plan 008) and may receive the `AdmittedContext` that admitted work is given (the type is in the inventory of admission types, so the core never sees it); Transactions also verifies lift and reopening statements (E1) | `domain` |
| A use case does not use `IdempotentCommands`: stored command documents belong to data access | `domain.service` |
| Permission names (`policies`) depend only on plain Java, common-domain and themselves: no port, use case, mapper, DTO or core type | `domain.service.policies` |
| Inbound code uses only input ports, DTOs and permission names (`policies`) of its service, and no JDBC, transaction, HTTP client, technical port or shared mechanism | `application` |
| DTOs, input ports, permission names and inbound code depend on nothing of the core (`applicationContractsHideTheCore`, no exception list); shared primitives such as `Money` and `Scope` are not the core of a service | `domain.service.dto`, `domain.service.ports.input`, `domain.service.policies`, `application` |
| Outbound adapters depend on no other adapter, application or container | `dataaccess`, `integration`, `messaging` |
| Of the domain service an outbound adapter sees only ports and DTOs, never an implementation; input ports are visible only to `messaging.listeners` and `messaging.outbox.relay`, which drive the application | `dataaccess`, `integration`, `messaging` |
| No `java.sql`, `javax.sql`, Spring JDBC, Jakarta Persistence, Hibernate, Flyway or PostgreSQL class is used | `integration`, `messaging` |
| No method of an input service port has a core entity in its return type or parameters, generics included | `domain.service.ports.input.service` |
| Data access has no web, HTTP or HTTP client API and nothing of `infrastructure.platform`; persisted `entities` never depend on the core | `dataaccess` |
| Each package below application, integration and messaging is an independent slice; in data access the outbox, the inbox and the aggregates are. Messaging slices share `messages` and `mappers` | adapter modules |
| Messaging has no remote client | `messaging` |
| Port packages hold only interfaces and their nested types | `domain.service.ports` |
| Every input service port has a separate `...Impl` in the domain service, outside the ports | input ports |
| Every adapter implements an output or data access port (listeners and relays call an input port); rows, repositories, mappers and messages are excluded by package | adapters |
| Every output port is implemented by an adapter, not by the container, and used by the domain service | output ports |
| The container only wires; only it holds a Spring Boot application, whose entry point only starts | `container` |
| Every class sits directly in a semantic package of the modular standard, matched exactly (`ModularRules.semanticPackages`): a package below or beside a listed one, such as a `dto` root, `dto.receipt`, `ports.input` or `application.exceptions`, is not one. `domain.service.policies` and `integration.guard` are listed. The data access `outbox` and `inbox` are flat, as the standard says (they are not aggregates): nothing sits below them, so `outbox.entities` or `inbox.adapters` is refused although `dataaccess.*.entities` matches the aggregate pattern. Only Transactions has `application.metrics`, holding only `BacklogGauges` (E2) | service |
| Remote clients in integration and messaging refuse an open transaction; no package cycle | service |

No service has a messaging module yet, so the messaging parts of these rules are shown by fixtures only.

A rule over an optional adapter module may select nothing only when the registry gives the service no
such module. Every other rule fails on an empty selection.

The purity rules are allow lists, so a new framework is refused without naming it.

### Routine scheduling

The rule selects `schedule` and `scheduling` packages of both layouts (`application`, `adapter.in`
and `domain.service`) and `messaging.outbox.relay`; `@Scheduled` counts also as a meta annotation. Forbidden are types named for recovery, reopening, lift, quarantine,
compensation, reassertion, restore, run tickets, evidence or unfinished operations, and everything in
`common-recovery-trust`. The ordinary saga retry (spec 008, D008-6) is permitted by its full names
only: the input port
`transactions.domain.service.ports.input.service.SagaRecoveryService` and
`transactions.domain.service.services.SagaRecoveryServiceImpl`. Further tests require the rule to
select classes in every service that has a scheduler, Reconciliation and Transactions among them, show
that without the exemption it refuses the recovery worker of Transactions, and require every
production type that a rule names to exist.

## Controlled violations

`RuleDetectionTest`, `ModularRuleDetectionTest`, `ModuleGraphTest` and `RegistryTest` run each rule
or check against input that breaks it and require the offender to be named. Compliant fixtures of
both layouts must pass, so a rule that rejects everything is also detected. The fixtures live in test
sources under `com.ebenyra.archfixtures`; registry and reactor cases use synthetic JSON and temporary
directories.

## Limits

Known gaps, open until the owner decides:

- The module graph does not restrict the external dependencies of the `dataaccess`, `messaging` and `integration`
  modules, apart from the ORM policy. The database rule above judges class dependencies, not the jars on the classpath
  (registered in `docs/delivery/release-blockers.md`).
- The coordinate check refuses a computed group or artifact; it does not resolve a version property, a BOM or an
  imported dependency management, which Maven resolves to artifacts that the resolved list judges.

Structure is checkable; placement of a rule is not. "No business logic in controllers" and "no
business ownership in shared code" are checked by proxy. Independent review covers the rest. ArchUnit
does not see SQL text, configuration files or test sources, nor classes named only in strings. The
transaction guard check looks for the call, not for its position, and knows HTTP and socket clients
only; no broker client exists yet. The scheduling rule judges direct dependencies and names, not what
a permitted use case does. The recovery record rule selects callers of the named quarantine and restore
mutators and checks their transaction entry points; it does not prove the flow of individual epoch values or
the position of a repository call inside a callback. The deterministic recovery race tests cover the real
paths; the separately governed lift retains its spec 008 admission comparison and regressions.

The dependency lists are those of the last build of each module; the local gate builds a fresh copy of
the tree. A `pom.xml` anywhere outside `target`, `.git`, `graphify-out` and `node_modules` must be in
the reactor, so a nested working copy inside the repository fails the gate.

## Changing a rule

A rule change is an architecture change. Update this page or ADR-018, add or adjust its controlled
violation, and request review. Never freeze or exclude a violation to make the gate pass.

A service directory may contain a hyphen that its package cannot, so the root package of a service is
the directory name without hyphens
(`recovery-control` and `recoverycontrol`, [ADR-020](../adr/ADR-020-recovery-control-plane.md)).

These narrowings have been made:

- Sealed types are not placeholders, because their permitted subtypes are their content.
- A `Throwable` in `adapter.out` need not implement a port, because it is a failure type of an
  adapter and not an adapter.
- A type nested in a port interface is part of that port's signature and not a port of its own.

The domain dependency restrictions are recorded in
[ADR-018 Amendment 1](../adr/ADR-018-architecture-patterns.md#amendment-1-of-2026-11-30-domain-dependencies-and-the-settlement-transaction).
