---
name: java-spring
description: Implement and review approved Java/Spring services, Maven reactor boundaries, approved JDBC or ORM-first/hybrid persistence, transaction wiring and local quality checks.
---

# java-spring

Read [ADR-013](../../../docs/adr/ADR-013-runtime.md),
[ADR-026](../../../docs/adr/ADR-026-modular-service-architecture.md),
[ADR-027](../../../docs/adr/ADR-027-service-persistence-strategy.md) and the
[modular standard](../../../docs/engineering/modular-service-architecture.md). Use the accepted
Java 25/Spring Boot 4.1.3/Maven container baseline unless a superseding ADR changes it.

- For Rich DDD, use physical Maven modules and domain aggregator; keep all framework/driver
  dependencies and Boot repackage execution out of core. Domain-service depends on core and
  pure application contracts and uses no Spring at all, stereotypes included (spec 008 D008-7);
  the container wires every use case explicitly. Only container generates an executable and takes
  `services/parent`; it declares its own infrastructure modules. Adapter libraries declare the
  Spring module they use, never a starter, and inherit nothing from a parent. Core, domain-service
  and common modules take `build/pure-parent`. Verify effective POMs, reactor/test classpaths and image.
- Use the registry and ADR-027: ORM-first only for S01, S03, S06, S10 and S15. Keep JdbcClient
  for other services and for justified SQL paths in the approved ORM services. No persistence
  technology change in a structural refactor. For ORM use separate entities/mappers in the
  persistence adapter, Flyway, explicit fetch plans and no schema auto-update or OSIV. For hybrid
  writes verify one transaction-bound DataSource, transaction manager, flush/refresh and rollback.
- Use `UnitOfWork` and existing transaction/admission semantics, not a remote call inside a DB
  transaction or implicit `@Transactional` replacement. A fenced service writes only through
  `admitted`, `admittedWith`, `admittedCall` or `admittedRun` (reads through `readOnly` or
  `snapshot`); never `required`, `run` or `call`. Exact money, no floats.
- Keep outbox/inbox, persisted saga, deadlines, authorization, OTel and private DB ownership as
  approved. Apply Spotless, Checkstyle, SpotBugs, JUnit/property/integration, architecture,
  concurrency, crash and recovery tests through `sh scripts/check-local.sh` and image/DR gates.
  No invented wrapper, passing evidence or hosted CI.
