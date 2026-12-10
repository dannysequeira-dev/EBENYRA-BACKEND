# S34 — communications

**Design only** | Operations and read models | P0/P1

Source: Backend Architecture and Microservices v0.1 (03), §5, S34; functional mapping [D35](../../docs/domains/d35.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own transactional message jobs, delivery evidence and preferences.

## Architecture profile
**Hexagonal / Functional Core / Adapters** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: light orchestration, versioned templates. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
MessageTemplate; CommunicationJob; DeliveryAttempt; PreferenceSnapshot; ProviderResponseRef.

Private logical DB: `db_communications`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: QueueMessage; CancelDelivery; RetryDelivery; PublishTemplate.

Published events: MessageQueued; MessageDelivered; MessageDeliveryFailed.

Collaborators: identity; cashier; transactions; settlement; player-account. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Minimize sensitive content; distinguish accepted vs pending; dedupe delivery; notification not authority.

Failed delivery remains pending/alerted; never reverse money or ticket.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
