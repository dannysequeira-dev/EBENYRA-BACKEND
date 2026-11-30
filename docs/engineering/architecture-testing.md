# Architecture testing standard

The [ADR-018](../adr/ADR-018-architecture-patterns.md) dependency rules are a mandatory local
quality gate, built with ArchUnit 1.5.1 in the test-only module `tests/architecture`. It runs in
`mvn verify`, so it is part of `sh scripts/check-local.sh`, the Git hooks and the pull script. No
hosted CI/CD is involved.

## What it inspects

The compiled production classes of every module under `com.ebenyra`, imported without test classes.
The gate first checks that it sees every service: each service directory with code must be listed in
the module descriptor and registered with a profile, and the import must not be empty.

## Rules

| Rule | Scope |
|---|---|
| No package cycle | all production code |
| No empty placeholder type; no empty or `package-info`-only source directory | all |
| `libs/money` depends only on Java | `libs/money` |
| Shared code depends on no service and declares no type named after a business concept | `libs` |
| No service imports another service | services |
| `domain` depends only on plain Java, shared primitives and itself: no Spring, JPA, JDBC, Kafka, HTTP, serialization, file, network or reflection API, and no technical port | refactored services |
| `application` depends on no adapter or framework | refactored services |
| Inbound adapters only call use cases: no query, transaction, publication, shared mechanism or outbound port | refactored services |
| Adapters live in a package per kind, and kinds are independent | refactored services |
| Domain and application name no adapter or configuration | refactored services |
| Every top-level outbound adapter class implements a port of its service or a technical port; every port is implemented by a concrete outbound adapter and used by the application | refactored services |
| The composition root may construct adapters and mechanisms, but calls no database, remote, messaging or transaction API, technical port or shared mechanism, and implements no port | refactored services |
| Every class sits in a layer | refactored services |

The purity rules are allow lists, so a new framework is refused without naming it.

## Controlled violations

`RuleDetectionTest` runs each rule against fixture code that breaks it and requires the offender to
be reported. A compliant fixture service must pass every layer rule, so a rule that rejects
everything is also detected. The fixtures live in test sources under `com.ebenyra.archfixtures`.

## Migration ratchet

While the correction is in progress, `ProductionArchitectureTest` names the services that predate
ADR-018 in `PENDING_REFACTOR`. Layer rules skip only those. Each must still be completely
unlayered, so a service that gains a layer must leave the set in the same change. Nothing may be
added. The set and this section are removed when it is empty.

## Limits

Structure is checkable; placement of a rule is not. "No business logic in controllers" and "no
business ownership in shared code" are checked by proxy: what a controller may reach, and what
shared code may depend on and be named. Independent review covers the rest. ArchUnit does not see
SQL text, configuration files or test sources.

## Changing a rule

A rule change is an architecture change. Update this page or ADR-018, add or adjust its controlled
violation, and request review. Never freeze or exclude a violation to make the gate pass.

These narrowings have been made:

- Sealed types are not placeholders, because their permitted subtypes are their content.
- A `Throwable` in `adapter.out` need not implement a port, because it is a failure type of an
  adapter and not an adapter.
- A type nested in a port interface is part of that port's signature and not a port of its own.

The domain rule is stricter than ADR-018 section 1: `domain` may use the shared core, but not its
technical ports or the types nested in them.
