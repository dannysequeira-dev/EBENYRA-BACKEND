# Architecture testing standard

The [ADR-018](../adr/ADR-018-architecture-patterns.md) dependency rules are a mandatory local
quality gate, built with ArchUnit 1.5.1 in the test-only module `tests/architecture`. It runs in
`mvn verify`, so it is part of `sh scripts/check-local.sh`, the Git hooks and the pull script. No
hosted CI/CD is involved.

## ADR-026 target and migration requirements

The rules below describe the current implemented gate, not proof that modular boundaries already
exist. [ADR-026](../adr/ADR-026-modular-service-architecture.md) and the
[modular standard](modular-service-architecture.md) define the Rich target. Extend the gate as part
of the [migration](../delivery/architecture-migration.md); do not disable its current checks.

- Validate the [profile registry](../architecture/service-profiles.json) against ADR-018, ADR-020,
  service cards and every materialized service. Only audited Wallet, Ledger and Transactions
  may use the recorded legacy Rich layout temporarily. No new Rich service may use it.
- Replace the blanket nested-module refusal with strict registration of the approved module
  graph for migrated Rich services; keep the existing check for other profiles. Discover all
  production classes from the current reactor/build; reject missing/duplicate module registration,
  uninspected classes, empty placeholders and stale installed artifacts.
- Check effective and transitive Maven dependencies (including parents/plugins), core purity,
  declared module directions, semantic folders, interface-only ports, separate implementations,
  DTO/message/persistence mapping boundaries, adapter independence, container-only executable
  wiring, no cycles and no cross-service or shared-to-service dependencies.
- Validate the ADR-027 registry persistence policy. Reject ORM dependencies/annotations in
  domain modules and JDBC-only production services; allow JPA/Hibernate only in approved
  persistence adapters and required container wiring. Include deliberate violations and compliant
  fixtures; do not claim hybrid transaction safety from structural checks alone.
- Keep the explicit `UnitOfWork`, SQL and remote-call transaction guard rules, all specialized
  financial/recovery/schedule rules, and existing non-Rich profile checks. If Spring DI is used in
  a migrated Rich domain-service, allow only the narrow ADR-026 DI exception; never transaction
  APIs or technical imports. Do not relax the legacy/non-Rich rules.
- For every rule or scope change, add a controlled violation and a compliant fixture. Include a
  wrong module dependency, hidden inherited dependency, missing registration, wrong port shape,
  direct controller-to-adapter call and cross-service/shared dependency. Require failure on an
  intentionally broken fixture; no vacuous match or broad ignore. Independent review validates
  semantics that structural tests cannot prove.
- A separately approved non-Java runtime requires equivalent build/import-graph enforcement,
  positive and negative fixtures, and integration into the existing local Docker gate. No new
  toolchain or hosted CI is authorized by this document.

## What it inspects

The compiled production classes of every module under `com.ebenyra`, imported without test classes.
The gate first checks that it sees every service: each service directory with code must be listed in
the module descriptor and registered with a profile, and the import must not be empty.

## Rules

| Rule | Scope |
|---|---|
| Every class belongs to a registered service or shared library | all production code |
| No package cycle | all production code |
| No empty placeholder type; no empty or `package-info`-only source directory | all |
| `libs/money` depends only on Java | `libs/money` |
| Shared code depends on no service and declares no type named after a business concept | `libs` |
| No service imports another service | services |
| `domain` depends only on plain Java, shared primitives and itself: no Spring, JPA, JDBC, Kafka, HTTP, serialization, file, network or reflection API, and no technical port | every service |
| `application` depends on no adapter, framework, file or reflection API | every service |
| Inbound adapters only call use cases: no database, transaction or HTTP client API, shared mechanism or outbound port. Broker publication is not yet covered | every service |
| Adapters live in a package per kind, and kinds are independent | every service |
| Domain and application name no adapter or configuration | every service |
| Every top-level outbound adapter class implements a port of its service or a technical port; every port is implemented by a concrete outbound adapter and used by the application | every service |
| The composition root may construct adapters, use cases and mechanisms, but calls no database, remote, messaging or transaction API, technical port, shared mechanism, or anything of its own domain, application or adapters, and implements no port | every service |
| The entry point declares only `main` and `builder` and depends only on application start-up types | every service |
| An outbound adapter that uses an HTTP client or socket checks that no transaction is open | every service |
| Every class sits in a layer | every service |

The purity rules are allow lists, so a new framework is refused without naming it.

Three tests check what bytecode rules cannot: no main source lives outside `com.ebenyra`, no module
is nested or unregistered under `libs` or `services`, and every inspected class comes from this
build and never from an installed artifact.

## Controlled violations

`RuleDetectionTest` runs each rule against fixture code that breaks it and requires the offender to
be reported. A compliant fixture service must pass every layer rule, so a rule that rejects
everything is also detected. The fixtures live in test sources under `com.ebenyra.archfixtures`.

## Limits

Structure is checkable; placement of a rule is not. "No business logic in controllers" and "no
business ownership in shared code" are checked by proxy: what a controller may reach, and what
shared code may depend on and be named. Independent review covers the rest. ArchUnit does not see
SQL text, configuration files or test sources.

## Changing a rule

A rule change is an architecture change. Update this page or ADR-018, add or adjust its controlled
violation, and request review. Never freeze or exclude a violation to make the gate pass.

A service directory may contain a hyphen that its package cannot, so the registration check compares
the directory name without hyphens with the last package segment (`recovery-control` and
`recoverycontrol`, [ADR-020](../adr/ADR-020-recovery-control-plane.md)). No rule changed.

These narrowings have been made:

- Sealed types are not placeholders, because their permitted subtypes are their content.
- A `Throwable` in `adapter.out` need not implement a port, because it is a failure type of an
  adapter and not an adapter.
- A type nested in a port interface is part of that port's signature and not a port of its own.

The domain dependency restrictions are recorded in
[ADR-018 Amendment 1](../adr/ADR-018-architecture-patterns.md#amendment-1-of-2026-11-30-domain-dependencies-and-the-settlement-transaction).
