---
name: ddd-hexagonal
description: Design, implement, migrate or review a service under its mandated EBENYRA architecture profile, including language-neutral Rich DDD module boundaries, pure domain, use-case contracts, ports, adapters and semantic packages.
---

# ddd-hexagonal

Read [ADR-018](../../../docs/adr/ADR-018-architecture-patterns.md),
[ADR-026](../../../docs/adr/ADR-026-modular-service-architecture.md),
[the profile registry](../../../docs/architecture/service-profiles.json),
[domain-driven design](../../../docs/engineering/domain-driven-design.md),
[modular service architecture](../../../docs/engineering/modular-service-architecture.md) and
[legacy/non-Rich hexagonal architecture](../../../docs/engineering/hexagonal-architecture.md).
Read the service card, ADR-013 and ADR-027. Never silently change profile or technology.

1. List invariants and the local transaction protecting each; preserve ADR-018 Amendment 1
   and any recorded exception. Put decisions in aggregates, immutable values and pure domain
   services, without frameworks, technical ports, storage, messaging or HTTP imports.
2. For Rich DDD, require physical modules: domain-core, domain-service, container and applicable
   inbound application, dataaccess, messaging or outbound integration adapters. Use the approved
   language's equivalent build boundary. Use semantic packages; no flat root or empty module.
3. Place application-service interfaces and other inbound/outbound/dataaccess contracts in
   `domain.service.ports` (or idiomatic equivalent), with separate implementations and DTOs.
   Use explicit constructor injection. The controller calls the inbound contract, never an
   implementation, repository or domain aggregate. A pure domain service is not an application
   service. Do not invent interfaces or aggregates for handlers without a real responsibility.
4. Rich dataaccess maps separate persistence rows to domain entities; Rich messaging maps external
   messages to application input/domain facts and versioned output envelopes. Keep adapters
   independent; composition root alone knows concrete wiring. For non-Rich profiles, retain the
   simpler existing rules without imposing Rich module or mapper ceremony.
5. Keep `UnitOfWork`, explicit conditional SQL, database guards, lock/check order, stable IDs,
   request hashes, persisted values, API/error shapes, outbox facts, receipts and recovery behavior.
   Do not introduce ORM, broker or runtime changes in a structural refactor.
6. Use `service-architecture-migration` for the existing layout migration. Refactor one service at a
   time under an approved plan, update tests and gate rules together, run the actual local and
   image/DR gates, and request independent Opus review before committing. Never weaken a rule.

EDA, CQRS, persisted sagas, outbox, inbox and state machines remain wherever the card or ADR
requires them. Load `saga-outbox-inbox` and `financial-integrity` for applicable work.
