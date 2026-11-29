# ADR-015 — Transport, messaging and contracts

- Status: accepted for synchronous contracts and outbox; broker product accepted but not yet deployed
- Date: 2026-11-28
- Owner: Danny Sequeira
- Affects: all services

## Options

HTTP/JSON with OpenAPI (proposed), gRPC (only for measured hot paths), Kafka-compatible broker
(proposed candidate), RabbitMQ, managed cloud brokers.

## Decision

- Synchronous HTTP/JSON with deadlines for authoritative guards and commands. Every mutating call
  carries a stable operation identity and a canonical payload hash; a timeout is resolved by lookup
  or by replaying the same command, never by a new key.
- Money crosses the wire as a decimal **string** plus currency code, never a JSON number.
- Durable facts are written to a producer-owned transactional outbox in the same local transaction
  as the state change, using the envelope in [flows and contracts](../architecture/flows-and-contracts.md).
- A Kafka-compatible log is the broker target for ordered, replayable streams. It is introduced only
  with the first real cross-service consumer; until then outbox rows are retained, not published.
  Consumers must use an inbox with deduplication; no exactly-once transport assumption.
- No broker comparison benchmark was run. Operating cost and managed-versus-self-hosted choice stay
  open until the hosting decision in ADR-016.

## Consequences, risks and rollback

Synchronous coordination couples availability; financial sagas therefore persist state and recover.
Contract changes are additive within a version. Rollback keeps the previous contract version served.
