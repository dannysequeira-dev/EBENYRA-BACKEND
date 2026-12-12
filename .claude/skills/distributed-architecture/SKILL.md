---
name: distributed-architecture
description: Review service boundaries, private DBs, sagas, event contracts and observability.
---
# distributed-architecture

Read constitution, architecture and relevant S/D cards. Identify single writer, sync guards, durable facts, outbox/inbox, versions, failure/replay and Grafana. Reject shared DB, invented delivery guarantees or premature stack choices. Output in English.


Read [ADR-026](../../../docs/adr/ADR-026-modular-service-architecture.md) and the
[modular standard](../../../docs/engineering/modular-service-architecture.md). Use the recorded
profile and approved runtime independently. Shared `common`/`infrastructure` code must have no
service dependency; interoperable versioned contracts, not domain classes, cross services or
languages. Load `saga-outbox-inbox` when changing a distributed workflow. No new broker or
runtime without approved scope; preserve ADR-015 and all recovery controls.
