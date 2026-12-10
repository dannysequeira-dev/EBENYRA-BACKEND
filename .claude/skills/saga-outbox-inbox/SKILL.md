---
name: saga-outbox-inbox
description: Design, migrate or review durable EBENYRA saga, outbox, inbox, event-mapping and replay mechanisms while preserving transaction, idempotency and recovery guarantees. Use for distributed workflow or shared-infrastructure changes.
---

# saga-outbox-inbox

Read [ADR-002](../../../docs/adr/ADR-002-financial-coordination.md),
[ADR-015](../../../docs/adr/ADR-015-transport.md),
[ADR-018](../../../docs/adr/ADR-018-architecture-patterns.md),
[ADR-026](../../../docs/adr/ADR-026-modular-service-architecture.md),
[the modular standard](../../../docs/engineering/modular-service-architecture.md) and the
owner service card. For money/recovery load `financial-integrity` and ADR-019 through ADR-025.

- Locate the owning business step graph, invariant, local transaction and durable state; keep
  domain rules local, pure contracts in the application boundary, and generic infrastructure
  business-neutral. Infrastructure imports no service or service-specific exceptions.
- Map domain facts to versioned integration envelopes and persist them with the local effect
  through the existing `UnitOfWork`. Keep receipts, stable IDs, canonical hashes, scope, ordering,
  lease/fencing and state transitions. Never split ADR-018's recorded local atomic exceptions.
- Publish only persisted envelopes after commit. ADR-015 does not permit introducing a broker
  relay before a real consumer exists. A consumer maps external messages to input ports, uses
  atomic inbox/effect deduplication, rejects altered payloads and acknowledges after commit.
  Assume at-least-once, not exactly-once. Retry/replay with bounded policy and observable failures.
- Run remote calls outside DB transactions. Resolve unknown outcomes by stable-key lookup/replay;
  compensation is an auditable idempotent command, not distributed rollback. Preserve recovery
  admission, quarantine, reassertion, signed evidence and separate control-plane trust.
- Keep persisted and wire contracts unchanged in a structural migration; new event schemas,
  consumer behavior or saga semantics require approved scope. Never create empty mechanisms.

Test crash before/after commit or publish, duplicate and altered payload, reordered/stale event,
retry exhaustion, lease loss, concurrent execution and partial DB restore with real evidence.
Do not fabricate a broker, test result, or production approval.
