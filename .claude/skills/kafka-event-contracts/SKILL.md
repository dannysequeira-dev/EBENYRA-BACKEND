---
name: kafka-event-contracts
description: Design/review Kafka messaging, outbox, replay and event consumers.
---

# kafka-event-contracts

Durable outbox/inbox, approved partition key, versioned schemas, correlation. At-least-once; idempotent effects, dedupe and payload conflict. Replay, lag, poison messages, bounded retry/DLQ. Never drop financial facts; broker private.


ADR-015 retains outbox facts without publishing until the first real consumer exists. Use
`saga-outbox-inbox` and ADR-026: messaging adapters own transport-specific messages/mappers,
listeners and publishers; domain events remain distinct. Publish the stored envelope only after
local commit. Shared broker infrastructure imports no service/domain exception. No broker or
schema change during a structural migration without separate approval.
