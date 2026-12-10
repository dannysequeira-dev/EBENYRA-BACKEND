---
name: ddd-hexagonal
description: Design or refactor a service under its mandated DDD and hexagonal architecture profile.
---

# ddd-hexagonal

Read first: [ADR-018](../../../docs/adr/ADR-018-architecture-patterns.md), the
[domain-driven design](../../../docs/engineering/domain-driven-design.md) and
[hexagonal architecture](../../../docs/engineering/hexagonal-architecture.md) standards, and the
service card. Use the profile on the card. Do not choose another one.

## Procedure

1. List the invariants and name the transaction that protects each one. That is the consistency
   boundary. An aggregate never spans two transactions or two services.
2. Put decisions in the domain: aggregates, value objects and domain services with no framework,
   persistence, messaging or HTTP import. Make illegal states unrepresentable or refused.
3. Write inbound ports as use cases and outbound ports as what the application needs, in domain
   language. An adapter implements a port; the application never names an adapter.
4. Keep controllers and schedulers thin: authenticate, map, call one use case, map the answer.
5. Add a transport or persistence representation only where its shape or lifetime differs from the
   domain model. No mapper that copies a record field for field without a reason.
6. Create a package only when it has a real class. No empty layers.

## When refactoring existing code

- Keep migrations, API shapes, error codes, persisted values, request hashes, lock order, outbox
  facts and recovery behaviour unchanged. A change to any of them is a separate, specified change.
- Keep database guards. The domain rule and the guard are two independent defences.
- Keep conditional SQL wherever it arbitrates concurrency; do not replace it with read-then-write.
- Moving a file is not a refactor. Move the decision to its owner and remove the old path.
- Refactor one service at a time, then run the [architecture-testing](../architecture-testing/SKILL.md)
  and quality gates and request an independent Opus review before committing.

## Complementary patterns

EDA, CQRS, persisted sagas, outbox, inbox and state machines stay where the card lists them.
Financial changes also load `financial-integrity`.
