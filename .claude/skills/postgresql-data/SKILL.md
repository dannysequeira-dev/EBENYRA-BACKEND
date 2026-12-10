---
name: postgresql-data
description: Design/review PostgreSQL persistence, migrations, recovery and concurrency.
---

# postgresql-data

Private DB/credentials per service; no cross-service SQL. Versioned migrations, exact money, constraints, idempotency uniqueness, locking/fencing. EXPLAIN, concurrent reserve, deadlock, restore and migration tests. SQLFluff.


Follow ADR-026 and [ADR-027](../../../docs/adr/ADR-027-service-persistence-strategy.md): JDBC
by default, ORM-first for the five registered services only, with justified JDBC paths. In Rich
DDD, dataaccess implements ports with distinct persistence representations and mappers. Never
replace conditional writes with generic saves; keep business decisions out of SQL/ORM callbacks.
Preserve database integrity constraints/triggers, Flyway history, transaction/lock order, recovery
admission and persisted formats. For hybrid persistence prove shared transaction participation,
flush/refresh, rollback, lost-update protection and outbox atomicity on real PostgreSQL. Keep the
existing financial/recovery services on JDBC; verify structural moves with real integration,
concurrency and restore tests.
