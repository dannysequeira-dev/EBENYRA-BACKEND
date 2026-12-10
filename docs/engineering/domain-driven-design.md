# Domain-driven design standard

Applies with the profile of [ADR-018](../adr/ADR-018-architecture-patterns.md). Business vocabulary
comes from the [domain cards](../domains/README.md) and the approved specification. Do not invent a
rule to fill a model.

For the Rich DDD profile, [ADR-026](../adr/ADR-026-modular-service-architecture.md) and the
[modular service standard](modular-service-architecture.md) mandate physical core/service and
adapter boundaries, explicit application-service contracts, separate persistence/message
representations, and a pure shared domain kernel. A core domain service is a pure business rule;
an application service orchestrates use cases. Do not move aggregate invariants into adapters or
facades. References below to `libs/money` and `platform.core` identify the current implementation;
move them only through the approved migration, with exact semantics preserved.

## Boundaries

- A bounded context owns its language and its data. One writer per fact; no shared domain model
  between services. Services exchange identifiers and published contracts, never classes.
- An **aggregate** is the set of data that one local transaction keeps consistent. Find it by
  listing invariants and asking which must hold at commit. Do not group entities that only share
  a subject.
- One transaction changes one aggregate. An exception needs an ADR that says why splitting it would
  break an invariant.
- Load only what the decision needs. A large aggregate may be loaded partially if the lock still
  covers every invariant that the decision reads.

## Building blocks

| Block | Use it when | Rules |
|---|---|---|
| Aggregate root | State has transitions or invariants | Its methods decide. No setter, no way to reach an illegal state |
| Entity | A part of an aggregate has identity and lifecycle | Reached through its root |
| Value object | A value has validation or behaviour | Immutable, validated on creation, equality by value |
| Domain service | A rule spans values and belongs to none | Stateless and pure |
| Domain event | Something other parts must learn happened | Past tense, produced by the decision. The publishing adapter maps it to the outbox contract |
| Repository | An aggregate is persisted | One per aggregate root, in domain language, explicit write methods |

- A **refusal that must be recorded** is a value returned by the decision. A refusal that must roll
  back is a problem that is thrown. Keep that difference: idempotency receipts depend on it.
- Money uses `libs/money`. No binary floating point.
- Time and randomness enter through a parameter or a port when a rule depends on them.
- The domain carries no credential, permission, transport, serialization or storage vocabulary.

## Persistence and concurrency

- The database stays a second line of defence with constraints and triggers.
- Where concurrent writers must be arbitrated, the repository keeps the conditional statement
  (row lock, compare-and-set, `ON CONFLICT`, lease fence) and reports the outcome. A read followed
  by an unconditional write is a defect.
- Persisted names, hash inputs and event contracts are compatibility surfaces. Renaming a domain
  type that appears in one of them is a contract change.

## Domain events and EDA

Domain events are in-process facts of one decision. Integration events are the versioned outbox
contract in [flows and contracts](../architecture/flows-and-contracts.md). The outbox adapter
translates one to the other in the same transaction as the state change. Event sourcing is not used
unless an ADR adopts it.

## CQRS and read models

A query that makes no decision reads through a read port and may return a view record directly. It
needs no aggregate. Add a separate store or projection only for a demonstrated need.

## Sagas and state machines

A saga is persisted state with explicit transitions. The domain owns the step graph and what each
result means; the application performs remote calls outside database transactions; the store fences
writes. Compensation exists only where an ADR defines it.

## Tests

Each aggregate and value object has unit tests without a framework or database. Concurrency,
idempotency, recovery and database guarantees stay in integration tests against PostgreSQL.
