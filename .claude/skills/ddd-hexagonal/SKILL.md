---
name: ddd-hexagonal
description: Design, implement or review a service under its mandated EBENYRA architecture profile, including language-neutral Rich DDD module boundaries, pure domain, use-case contracts, ports, adapters and semantic packages.
---

# ddd-hexagonal

Read [ADR-018](../../../docs/adr/ADR-018-architecture-patterns.md),
[ADR-026](../../../docs/adr/ADR-026-modular-service-architecture.md),
[the profile registry](../../../docs/architecture/service-profiles.json),
[domain-driven design](../../../docs/engineering/domain-driven-design.md),
[modular service architecture](../../../docs/engineering/modular-service-architecture.md) and, for
every profile other than Rich DDD,
[hexagonal architecture](../../../docs/engineering/hexagonal-architecture.md).
Read the service card, ADR-013 and ADR-027. Never silently change profile or technology.

1. List invariants and the local transaction protecting each; preserve ADR-018 Amendment 1
   and any recorded exception. Put decisions in aggregates, immutable values and pure domain
   services, without frameworks, technical ports, storage, messaging or HTTP imports.
2. A Rich DDD service (today Wallet, Ledger and Transactions; every future Rich service from its first
   materialization) uses physical modules: domain-core, domain-service, container and the applicable
   application (inbound), dataaccess, messaging or integration modules, in the approved language's
   equivalent build boundary. Use the semantic packages of the standard; no flat root, no empty
   module, no package below or beside a listed semantic package. Moderate, light, functional-core,
   simplified-CQRS and infrastructure profiles (Reconciliation and Recovery Control today) keep the
   package layout of the hexagonal standard (`adapter.in`, `adapter.out`, `application.port`,
   `config`); never impose the Rich module or mapper ceremony on them, and never use that layout for a
   Rich service.
3. Put application-service interfaces and other inbound/outbound/dataaccess contracts in
   `domain.service.ports` (or the idiomatic equivalent), with separate `Impl` classes and DTOs.
   DTOs, input ports and permission names (`domain.service.policies`) state their own types and never
   depend on the core; use cases map. Use explicit constructor injection; the container wires every
   use case, and domain-service uses no Spring. The controller calls the inbound contract, never an
   implementation, repository or aggregate. A pure domain service is not an application service. Do
   not invent interfaces or aggregates for handlers without a real responsibility.
4. Rich dataaccess maps separate persistence rows to domain entities (a stored command receipt is a
   dataaccess representation behind a transport-neutral port); Rich messaging maps external messages
   to application input/domain facts and versioned output envelopes. Keep adapters independent;
   only the composition root knows concrete wiring.
5. Keep `UnitOfWork`, explicit conditional SQL, database guards, lock/check order, stable IDs,
   request hashes, persisted values, API/error shapes, outbox facts, receipts and recovery behavior.
   A fenced service writes only under admission (`admitted`, `admittedWith`, `admittedCall`,
   `admittedRun`). Do not introduce ORM, broker or runtime changes in a structural refactor.
6. The ADR-026 migration of Wallet, Ledger and Transactions is complete on the spec 008 branch.
   Refactor or extend a service one bounded checkpoint at a time under an approved plan; use
   `service-architecture-migration` only for a future structural migration or a new Rich service.
   Update tests and gate rules together, run the actual local and image/DR gates, and request
   independent review before committing. Never weaken a rule.

EDA, CQRS, persisted sagas, outbox, inbox and state machines remain wherever the card or ADR
requires them. Load `saga-outbox-inbox` and `financial-integrity` for applicable work.
