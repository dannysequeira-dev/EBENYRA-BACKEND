# ADR-018 — Architecture pattern per service

- Status: accepted (owner mandate)
- Date: 2026-11-29
- Owner: Danny Sequeira
- Affects: S01 to S35, API Gateway, WebSocket Gateway, `libs/money`, `libs/platform`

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
