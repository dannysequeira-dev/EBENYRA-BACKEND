# S29 — reconciliation

**Partially implemented, synthetic only** ([progress](../../docs/delivery/implementation-progress.md)) | Finance | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S29; functional mapping [D30](../../docs/domains/d30.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own reconciliation runs, treasury views, discrepancies and resolution cases.

## Architecture profile
**Moderate DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: audit CQRS, discrepancy workflow, outbox. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
ReconciliationRun; ExternalStatement; BalanceCheckpoint; Discrepancy; TreasuryPosition; ResolutionCase.

Private logical DB: `db_reconciliation`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: RunReconciliation; ImportStatement; ClassifyDiscrepancy; OpenResolution; VerifyCorrection.

Published events: ReconciliationPassed; ReconciliationFailed; DiscrepancyOpened; TreasuryAlertRaised.

Collaborators: ledger; wallet; transactions; cashier; wager-order; payment-adapter; reporting. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Evidence, version and cutoff; corrections requested from owner, never directly edit balance/journal.

Alert or block affected operations per approved thresholds; do not hide drift.

## Recovery fence
Every change of this service's financial tables is admitted under a gate that follows the state of the external recovery control plane ([ADR-020](../../docs/adr/ADR-020-recovery-control-plane.md#the-fence-in-the-four-services)). The service refuses with a retryable 503 while it is fenced, without a valid lease, or in another epoch; the database refuses a write that skipped admission. The configuration for it is required, and nothing disables it.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.

## Implemented slice

`POST /v1/reconciliation/runs`, `GET /v1/reconciliation/runs/{id}`,
`GET /v1/reconciliation/discrepancies`. For each wallet it reads the Wallet snapshot, the Ledger
journals, the pending operations and the Wallet version again, and compares net effects. It never
corrects anything. A discrepancy that reproduces on a second reading is recorded and the wallet is
frozen against new holds; only the Wallet's governed two-principal release lifts the freeze. A run
also reports player cash lines that no wallet of the scope explains (orphan accounts). `PASSED`
requires every wallet to agree with nothing in flight and no orphan. Source reads are paged and a
history that changes between pages is read again. Wallet checks run with bounded parallelism.
External statements, checkpoints, treasury views, resolution cases and scheduling are not
implemented.

**Upgrade order:** Wallet, Ledger and Reconciliation may be upgraded in any order, because a read
without a `limit` stays complete. A Reconciliation build that pages requires the Wallet and Ledger
that serve the orphan account listing; against older ones a run ends `FAILED`.
