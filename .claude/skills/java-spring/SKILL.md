---
name: java-spring
description: Implement and review approved Java/Spring services, Maven reactor boundaries, explicit JDBC persistence, transaction wiring and local quality checks.
---

# java-spring

Read [ADR-013](../../../docs/adr/ADR-013-runtime.md),
[ADR-026](../../../docs/adr/ADR-026-modular-service-architecture.md) and the
[modular standard](../../../docs/engineering/modular-service-architecture.md). Use the accepted
Java 25/Spring Boot 4.1.3/Maven container baseline unless a superseding ADR changes it.

- For Rich DDD, use physical Maven modules and domain aggregator; keep all framework/driver
  dependencies and Boot repackage execution out of core. Domain-service depends on core and
  pure application contracts, with minimal optional DI annotations only. Prefer explicit wiring.
  Only container generates an executable; verify effective POMs, reactor/test classpaths and image.
- Keep `JdbcClient`, explicit SQL, separate persistence row mapping and conditional concurrency
  writes; no ORM/JPA. Use `UnitOfWork` and existing transaction/admission semantics, not a remote
  call inside a DB transaction or implicit `@Transactional` replacement. Exact money, no floats.
- Keep outbox/inbox, persisted saga, deadlines, authorization, OTel and private DB ownership as
  approved. Apply Spotless, Checkstyle, SpotBugs, JUnit/property/integration, architecture,
  concurrency, crash and recovery tests through `sh scripts/check-local.sh` and image/DR gates.
  No invented wrapper, passing evidence or hosted CI.
