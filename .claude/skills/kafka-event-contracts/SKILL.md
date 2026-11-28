---
name: kafka-event-contracts
description: Design and review Kafka-compatible messaging, outbox, replay and event consumers.
---

# kafka-event-contracts

Durable outbox/inbox, partition by approved aggregate scope, version schemas, retain event/correlation IDs. At-least-once transport; idempotent effects, dedupe and payload conflict. Define replay, lag, poison messages, bounded retry/DLQ, retention and recovery. Never discard financial facts. Contract-test compatibility and ordering; broker private, authenticated, monitored.
