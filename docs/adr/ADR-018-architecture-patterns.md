# ADR-018 — Architecture pattern per service

- Status: accepted (owner mandate). Amended on 2026-11-30: see
  [Amendment 1](#amendment-1-of-2026-11-30-domain-dependencies-and-the-settlement-transaction)
- Date: 2026-11-29
- Owner: Danny Sequeira
- Affects: S01 to S35, API Gateway, WebSocket Gateway, `libs/money`, `libs/platform`

**Decision update (2026-12-10):** [ADR-026](ADR-026-modular-service-architecture.md) supersedes
specific physical packaging, wiring, port and representation decisions for Rich DDD services.
This record's profile assignments, explicit transaction and SQL concurrency decisions, financial
boundaries, and Amendment 1 remain authoritative. The historical text below is retained.

## Context

The service cards only suggested patterns, and no rule was enforced. In the first four services
(S24, S25, S28, S29) business rules, SQL, framework wiring and HTTP error types shared classes. The
owner suspended functional expansion until every existing service follows a mandated profile and
the profiles are enforced by tests.

## Options

1. Keep suggested patterns and rely on review: rejected, nothing detects drift.
2. One identical layered template for all services: rejected, it adds ceremony to adapters and read
   models and hides where the real invariants are.
3. A profile per service, enforced by architecture tests: **chosen** (owner mandate).

## Profiles

| Profile | Services |
|---|---|
| Rich DDD + Hexagonal | S04, S05, S07, S09, S10, S12, S15, S17, S19, S21, S22, S23, S24, S25, S26, S28 |
| Moderate or Light DDD + Hexagonal | S01, S02, S03, S06 (light), S13, S18, S20, S29, S31, S32 |
| Hexagonal / Functional Core / Adapters | S08, S11, S27, S30, S34 |
| Simplified Architecture / CQRS / Orchestration | S14, S16, S33, S35 |
| Infrastructure-oriented | API Gateway, WebSocket Gateway |

The [service catalog](../../services/README.md) cards state each profile. A change of profile needs
a superseding ADR.

## What each profile requires

| Profile | Required | Not required |
|---|---|---|
| Rich DDD + Hexagonal | Aggregates that own their invariants and transitions, value objects, domain events, repository and gateway ports, application use cases | An interface per use case |
| Moderate or Light | A framework-free domain for the rules that exist, application use cases, ports for every external dependency | Aggregates or events with no invariant behind them |
| Functional Core | Pure functions over immutable values in the core; all input and output in adapters behind ports | Aggregates, repositories for stateless work |
| Simplified | Thin orchestration or projection code, ports at external boundaries, separate read and write paths where they differ | A rich domain layer |
| Infrastructure-oriented | Filters, routing and protocol handling grouped by concern; no business decision | Domain and application layers |

EDA, CQRS, persisted sagas, outbox, inbox and state machines are complementary and stay wherever a
card or an accepted ADR requires them. The dependency rules are in
[hexagonal architecture](../engineering/hexagonal-architecture.md).

## Decisions for the shared code and the Java services

1. **Shared core.** `com.ebenyra.platform.core` is framework-free: the error type, the tenant and
   book scope, request hashing, and the technical ports (unit of work, outbox writer, idempotent
   commands). Domain and application code may use it and `libs/money`, and no other shared package.
   It is a package, not a separate module; the architecture tests enforce its purity.
2. **No business ownership in shared code.** `libs/platform` holds technical mechanisms. Event,
   aggregate and permission names belong to the services.
3. **Errors.** Domain and application code throw a framework-free problem with a kind, a stable
   code, a safe message and a retryable flag. The web adapter alone maps the kind to a status.
4. **Transaction boundary.** The application layer opens transactions through a `UnitOfWork` port,
   implemented with `TransactionTemplate`. This was chosen over `@Transactional` on use cases, which
   couples the application to Spring proxies and hides where a transaction starts, and over
   transactional decorators, which double the class count. It keeps ADR-002 visible: no database
   transaction spans a remote call.
5. **Wiring.** Domain and application classes carry no framework annotation. A `config` package per
   service is the composition root.
6. **Ports.** Inbound ports are concrete application services named after use cases. Outbound ports
   are interfaces in `application.port`. An adapter may also implement a technical port of the
   shared core.
7. **Concurrency stays in SQL.** Row locks, conditional updates, `ON CONFLICT` arbitration, lease
   fencing and database triggers remain. The domain decides; the database arbitrates between
   concurrent writers. A repository exposes explicit writes, not a generic save.
8. **No ceremony.** No persistence row class, transport copy or identifier wrapper unless its shape
   or meaning differs. Wrapping an identifier would also change persisted request hashes.

## Consistency boundaries of the existing services

| Service | Boundary |
|---|---|
| S24 | `Wallet`, one per wallet account, with its holds, release requests and movements. The wallet row lock is the aggregate lock |
| S28 | `Journal`, header and lines, immutable once committed. No lock; uniqueness arbitrates |
| S25 | `MoneyOperation` (the saga instance, with its resume requests), `Reservation` and `IntentDecision` |
| S29 | `ReconciliationRun`; discrepancies are append-only evidence |

**Recorded exception.** The S25 commit decision point of
[ADR-002](ADR-002-financial-coordination.md) changes `Reservation`, `IntentDecision` and
`MoneyOperation` in one local transaction. It is deliberate: it is what makes a single decision per
reservation and a single verdict per key atomic. It must not be split.

## Compatibility during the refactor

Migrations, HTTP request and response shapes, error codes and statuses, persisted enum names,
request hash inputs, downstream command and posting keys, receipt documents, outbox event names,
versions and payloads, metric names, lock order and check order do not change. Characterization
tests pin them before code moves.

## Evidence

Inventory of the production code and migrations of S24, S25, S28, S29 and the shared libraries, and
a read-only Opus design analysis on 2026-11-29. No performance claim is made.

## Consequences and risks

- More types and an explicit composition root per rich service.
- A refactor of working financial code can change behaviour. Mitigation: characterization tests,
  the existing integration, concurrency and recovery tests, one service per commit, and an
  independent review of each.
- Architecture tests check dependencies and structure. They cannot prove that a rule is in the right
  place; review does that.

## Rollback

No migration or wire format changes, so reverting a service's refactor commit restores the previous
code against the same data.

## Approval

Owner mandate of 2026-11-29 ("mandatory architecture correction").

## Amendment 1 of 2026-11-30: domain dependencies and the settlement transaction

- Approval: the owner approved these clarifications in principle on 2026-11-30.
- Nothing above is edited. Where this amendment differs, it governs.
- Both items change what the original text allows or records. They are stated as changes.

### A1.1 The domain may not use all of the shared core

**Original.** Decision 1 lists the technical ports (unit of work, outbox writer, idempotent
commands) as part of `com.ebenyra.platform.core` and says that domain and application code may use
it.

**Change.** This narrows decision 1 for the domain only. The application layer is unchanged. A class
in a service `domain` package may depend only on:

| Allowed | Not allowed |
|---|---|
| Primitives and plain `java..` types | `java.sql`, `java.net`, `java.rmi`, `java.io`, `java.nio`, `java.lang.reflect`, `java.lang.invoke`, `java.lang.foreign`, `java.util.prefs` |
| `com.ebenyra.money` | any other shared package, so every framework, driver and serialization library |
| `com.ebenyra.platform.core` | `UnitOfWork`, `OutboxWriter`, `IdempotentCommands` and any type nested in them |
| Its own service `domain` | `application`, `adapter` and `config` of any service |

The application layer is also refused the same JDK file and reflection packages.

**Rationale.** A decision takes values and returns a value. A domain that can open a transaction,
write a fact or claim a command key can decide when state is durable, which hides the transaction
boundary that decision 4 puts in the application layer. File and reflection APIs would let a rule
read hidden state or name an adapter by text, which no dependency rule can see.

**Not enforced.** The rule does not refuse clock or random sources such as `Instant.now()` or
`UUID.randomUUID()`, threads, processes or environment access. The
[domain standard](../engineering/domain-driven-design.md) still requires time and randomness that
a rule depends on to enter through a parameter or port; review covers it. The `Movement` identifier
generated in the Wallet domain is an identity, not a rule input.

### A1.2 Settlement is a second recorded multi-aggregate transaction

**Original.** The recorded exception names only the commit decision point of ADR-002.

**Addition.** It records behavior that existed before the refactor and was not listed. When a saga
ends, one local transaction of the Transactions database:

1. records the end of the `MoneyOperation`, only while the caller still holds its lease at the
   expected step (the success path also writes the step receipt);
2. moves the `Reservation` from the state the operation left it in, if the operation has one; and
3. appends the `MoneyOperationCommitted` or `MoneyOperationRejected` outbox fact.

All of it commits or none of it does. If the reservation cannot move, the transaction rolls back and
the operation stays pending. Splitting it could leave a succeeded operation with an unsettled
reservation, or a fact for a change that did not happen. It must not be split.

**Local consistency is not distributed coupling.** The exception allows several aggregates of one
service, in that service's own database, in one local transaction. It does not allow:

- a table, connection or schema of another service;
- a transaction that spans two databases, or any two-phase commit;
- a remote call while the transaction is open. Wallet and Ledger effects happen before it, as
  idempotent commands whose results the saga records (ADR-002).

**Evidence.** `SagaEngine.advance` and `SagaEngine.reject` open the only unit of work that reaches
`finish`. The service has one data source. The remote step adapters refuse to run while a
transaction is active, `TransactionBoundaryIT` proves it with a real transaction manager, and an
architecture rule requires that check of every adapter that calls another system.
`AbruptTerminationIT` kills the process inside this transaction and finds nothing of it committed.

**Rollback.** This amendment documents and enforces. Reverting it changes no data or wire format.

## Path note (2026-12-14, spec 008)

Paths and packages named above are those of the time of writing. `libs/money` is now `common/java/common-domain`.
`com.ebenyra.platform.core` is split: errors, scope, hashing and derived identities are in `common-domain`;
`UnitOfWork`, `OutboxWriter`, `IdempotentCommands` and the admission types are in `common/java/common-application`
(`com.ebenyra.common.application.ports`); signed statements and trust types are in `common/java/common-recovery-trust`.
The technical mechanisms of `libs/platform` are in `infrastructure/`. See the
[type mapping](../../specs/008-adr-026-modular-migration/evidence/c2-shared-modules.md). The decisions are unchanged
by this note.
