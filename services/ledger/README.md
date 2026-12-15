# S28 — ledger

**Partially implemented, synthetic only** ([progress](../../docs/delivery/implementation-progress.md)) | Finance | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S28; functional mapping [D29](../../docs/domains/d29.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own accounting truth, balanced journals, accounts and immutable reversals.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: append-only journal, strict local transaction, outbox. Other implementation choices require an approved specification and ADR.

## Code layout (ADR-026)
Modular Rich DDD ([standard](../../docs/engineering/modular-service-architecture.md#materialized-layout-spec-008)). Modules under `services/ledger/`:

| Module | Content |
|---|---|
| `ledger-domain/ledger-domain-core` | Entities, value objects, events and pure rules |
| `ledger-domain/ledger-domain-service` | Input, output and data access ports, application DTOs, use cases |
| `ledger-application` | REST controllers |
| `ledger-dataaccess` | JDBC adapters, persisted rows and their mappers, outbox adapter |
| `ledger-container` | Composition root, entry point, `ledger.yml`, Flyway migrations; the only executable (`ebenyra-ledger`) |

## Owned conceptual model
LedgerAccount; JournalTransaction; JournalEntry; PostingInstruction; ReversalReference; AccountingPeriod.

Private logical DB: `db_ledger`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: PostBalancedJournal; ReverseJournal; GetJournal; GetAccountPosition; ClosePeriod.

Published events: JournalPosted; JournalReversed; LedgerPeriodClosed.

Collaborators: transactions; reconciliation; wallet. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
At least two journal lines, balance per currency, unique posting; no update/delete; explicit transfer across scopes.

Reject unbalanced journals atomically; no final credit without durable receipt.

## Recovery fence
Every change of this service's financial tables is admitted under a gate that follows the state of the external recovery control plane ([ADR-020](../../docs/adr/ADR-020-recovery-control-plane.md#the-fence-in-the-four-services)). The service refuses with a retryable 503 while it is fenced, without a valid lease, or in another epoch; the database refuses a write that skipped admission. The configuration for it is required, and nothing disables it.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.

### Recovery evidence and reassertion (ADR-019)

`GET /internal/v1/positions/player-cash/{wallet}/journal-facts` (`ledger:read`) states the identity of
every journal that moved the wallet: operation, intent fingerprint, reservation and reversal. Post and
reversal accept the header `Ebenyra-Recovery-Mode: REASSERT`, admitted only in the reassertion phase.


`GET /internal/v1/journals/by-posting-key/{key}?tenantId&bookId&operationId&intentHash`
(`ledger:receipt:read`, granted to Transactions only, ADR-024) returns, read only and in every recovery
phase, the journal that the posting key created, when it was recorded for that operation and intent
(`identity` `MATCH`). Another operation or intent is `MISMATCH` and a journal older than intent
fingerprints is `UNRECORDED`; both carry no journal. An unknown key is `404`.
