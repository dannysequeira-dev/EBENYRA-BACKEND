---
name: postgresql-data
description: Design/review PostgreSQL persistence, migrations, recovery and concurrency.
---

# postgresql-data

Private DB/credentials per service; no cross-service SQL. Versioned migrations, exact money, constraints, idempotency uniqueness, locking/fencing. EXPLAIN, concurrent reserve, deadlock, restore and migration tests. SQLFluff.


For Rich DDD follow ADR-026: dataaccess implements domain-service repository ports with distinct
persistence rows, mappers and explicit `JdbcClient` SQL under ADR-013. Do not introduce JPA or
replace conditional updates with generic saves. Preserve migration history, transaction/lock
order, recovery admission, database guarantees and persisted formats; structural moves must be
verified by actual integration/concurrency/restore tests.
