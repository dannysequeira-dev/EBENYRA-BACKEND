# S24 — wallet

**Partially implemented, synthetic only** ([progress](../../docs/delivery/implementation-progress.md)) | Finance | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S24; functional mapping [D26](../../docs/domains/d26.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own spendability, cash/bonus buckets, holds and balance control journal.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: reservations, local concurrency, outbox. Other implementation choices require an approved specification and ADR.

## Code layout (ADR-026)
Modular Rich DDD ([standard](../../docs/engineering/modular-service-architecture.md#materialized-layout-spec-008)). Modules under `services/wallet/`:

| Module | Content |
|---|---|
| `wallet-domain/wallet-domain-core` | Entities, value objects, events and pure rules |
| `wallet-domain/wallet-domain-service` | Input, output and data access ports, application DTOs, use cases |
| `wallet-application` | REST controllers |
| `wallet-dataaccess` | JDBC adapters, persisted rows and their mappers, outbox adapter |
| `wallet-container` | Composition root, entry point, `wallet.yml`, Flyway migrations; the only executable (`ebenyra-wallet`) |

## Owned conceptual model
WalletAccount; BalanceBucket; FundReservation; SpendabilitySnapshot; WalletControlJournal.

Private logical DB: `db_wallet`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: ReserveFunds; CaptureFunds; ReleaseFunds; ApplyLedgerConfirmedMovement; GetAvailableBalance.

Published events: FundsReserved; ReservationCaptured; FundsReleased; WalletBalanceChanged.

Collaborators: transactions; ledger; reconciliation. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
No negative ordinary spendability; serialize per wallet; permanent value change references confirmed ledger journal.

Unconfirmed ledger effect stays pending; replay/reconcile, never manually edit balance.

## Recovery fence
Every change of this service's financial tables is admitted under a gate that follows the state of the external recovery control plane ([ADR-020](../../docs/adr/ADR-020-recovery-control-plane.md#the-fence-in-the-four-services)). The service refuses with a retryable 503 while it is fenced, without a valid lease, or in another epoch; the database refuses a write that skipped admission. The configuration for it is required, and nothing disables it.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.

### Recovery evidence and reassertion (ADR-019)

`GET /internal/v1/wallets/{id}/recovery-evidence` (`wallet:audit`) states in one snapshot the freeze
sequence, the status and every operation that has an effect on the wallet with its stored intent
fingerprint. The effect commands accept the header `Ebenyra-Recovery-Mode: REASSERT`; the Wallet then
admits them only in the reassertion phase and never stores a denial of them (`REASSERT_DEFERRED`).


`GET /internal/v1/wallets/{id}/receipts/{commandKey}?tenantId&bookId&operationId&intentHash`
(`wallet:receipt:read`, granted to Transactions only, ADR-024) returns, read only and in every recovery
phase, the receipt stored for the command key, unchanged, when it was recorded for that operation, intent
and wallet (`identity` `MATCH`). Another operation or intent is `MISMATCH` and an older receipt is
`UNRECORDED`; both carry no receipt. An unknown key is `404`.
