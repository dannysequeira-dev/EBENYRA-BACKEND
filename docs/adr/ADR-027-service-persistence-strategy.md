# ADR-027 — Persistence strategy by service

- Status: accepted technology direction (owner decision); implementation and evidence pending
- Date: 2026-12-10
- Owner: Danny Sequeira
- Affects: Java services, dataaccess adapters, container wiring, persistence and architecture gates
- Partially supersedes: ADR-013 (the blanket no-ORM decision only)
- Related: ADR-006, ADR-014, ADR-015, ADR-018, ADR-026, ADR-002 and ADR-019 through ADR-025

## Context

The owner wants the backend to own all business decisions and the database to store and protect
its data. Physical adapter boundaries make JDBC versus ORM an implementation choice, independent
of the DDD profile. The existing financial kernel deliberately uses explicit SQL and has extensive
concurrency, admission, idempotency and recovery guarantees. Replacing it offers no demonstrated
benefit. Catalog and configuration services can benefit from ORM mapping and lifecycle tooling.

## Options

1. JdbcClient everywhere: simplest baseline; does not exploit ORM where aggregate persistence is
   conventional and relational mappings dominate implementation effort.
2. ORM everywhere: rejected; unnecessary migration risk and implicit write behavior in critical
   financial, concurrency and recovery paths.
3. Service-specific persistence policy: chosen. Approve a bounded ORM-first set and retain JDBC
   for every other Java service, with deliberate explicit SQL inside approved hybrid services.

## Decision

Keep Java 25, Spring Boot, Maven, PostgreSQL and existing language/engine approvals unchanged.
For the following services, approve Jakarta Persistence with Hibernate as the intended primary
persistence implementation, using Spring Data JPA where useful. Use JdbcClient for justified
specialized reads, bulk operations, locks, atomic conditional writes and other SQL-sensitive paths.
An ORM-first service may therefore be hybrid; it need not use JDBC merely to satisfy a template.

| ID | Service | ORM-first scope and safety requirement |
|---|---|---|
| S01 | tenancy-policy | Tenant/book/brand and versioned configuration; explicit concurrency for policy publication, immutable effective versions and fail-closed policy resolution |
| S03 | player-account | Profiles, membership and preferences; unique membership, scoped access and durable status history; no eligibility bypass |
| S06 | sports-catalog | Sports, competitions, seasons and participants; canonical identity, revision uniqueness and audited merges |
| S10 | market-catalog | Definitions, selections, templates and revisions; atomic market identity, canonical specifiers and no invalid publication |
| S15 | bet-product-rules | Product definitions, rule versions and pay tables; immutable approved versions, no payout calculation in SQL or ORM callbacks |

All other Java services default to explicit SQL via JdbcClient if persistent. In particular keep
Wallet, Ledger, Transactions, Reconciliation and Recovery Control on their existing JDBC paths.
Do not add JPA dependencies to them, rewrite their transactions or weaken their tests as part of
ADR-026. API and WebSocket gateways remain stateless unless separately approved. An ORM-first
service that cannot demonstrate equivalent integrity must use explicit SQL for the affected path;
if the service-wide strategy changes, update the registry and obtain a recorded ADR decision.
Additional ORM services or languages require a new approved decision, not agent discretion.

## Ownership and boundaries

- Domain core owns decisions, invariants, state transitions and mathematical rules; no JPA,
  Hibernate, SQL, persistence annotations, generated proxies or lazy collections in the core.
- Domain service owns use cases and local transaction semantics; repository ports expose domain
  language and explicit outcomes, never EntityManager, persistence entities or generic CRUD APIs.
- Put JPA entities, Spring Data repositories, native queries, JdbcClient and mapping in the owning
  outbound persistence adapter (dataaccess module in Rich services). Map persistence representations
  to domain objects and DTOs before crossing the boundary. Container wires only the chosen stack.
- The database stores data and enforces integrity: private DB/roles, keys, constraints, indexes,
  local transactions, locks, conditional writes, append-only and recovery/admission protections.
  No stored procedures, triggers or ORM entity callbacks that own odds, payouts, acceptance,
  settlement, eligibility, risk, commercial policy or saga orchestration. Existing protective SQL,
  triggers and fencing remain mandatory; do not remove them in the name of a passive database.
- Keep Flyway as schema authority; disable automatic schema creation/update in deployed environments
  and disable open-session-in-view. Do not use implicit cascading deletes for authoritative history,
  or expose lazy entities through APIs. Use explicit fetch plans, bounded pagination and measured
  query plans. Pin provider/dependency versions through the approved BOM/toolchain at implementation.

## Transaction and hybrid safety

Preserve one service-local database and one atomic transaction for state and its required receipts,
Outbox facts and inbox effects. Keep the ADR-018 UnitOfWork contract and explicit admission,
lock/check order, isolation and multi-aggregate exceptions. No remote call or broker publication
inside an open database transaction. Do not replace these semantics with implicit proxy transactions.

Where a service combines JPA and JdbcClient, wire one compatible transaction manager and the same
transaction-bound DataSource/connection. Prove this with real PostgreSQL integration tests; do not
assume framework auto-configuration is sufficient. Account for pending ORM changes before direct
SQL (explicit flush where required), stale managed state after SQL (refresh/clear or disjoint state),
rollback, version checks and locking. Avoid two writers to the same aggregate within one operation.
Prefer one persistence path per atomic write when mixing is unnecessary. Repository adapters must
make conflicts and write outcomes explicit and preserve exact values and wire/storage formats.

## Acceptance, evidence and rollback

No ORM service is implemented or proven safe by this ADR. Before materializing an ORM-first service,
include mapping, migration and transaction wiring in its scoped spec/plan. Test real PostgreSQL
concurrent conflicting writes, uniqueness, lost-update prevention, version publication/history,
rollback (including outbox and receipts when applicable), tenant isolation, restart/restore, and
representative query counts, plans and workload limits. For hybrid paths, prove both technologies
roll back together and stale state cannot overwrite direct SQL changes. Add positive and controlled
negative architecture fixtures: ORM in core/application or JDBC-only service fails; legitimate
adapter mapping passes. Run existing local Docker gates and independent review; no hosted CI.
If evidence is inadequate, retain or switch the specific operation to explicit JDBC; stop on any
semantic regression. A service-wide change needs documented approval and registry synchronization.

No comparative benchmark or production-safety claim is made. The owner approved the bounded
hybrid direction on 2026-12-10; scoped implementation, tests, review and existing G3/G6 release
obligations remain separate. ADR-026 remains a structural migration only, with no persistence
technology change to any materialized service.
