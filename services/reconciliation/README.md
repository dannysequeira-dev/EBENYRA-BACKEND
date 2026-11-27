# S29 — reconciliation

**Design only** | Finance | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S29; functional mapping [D30](../../docs/domains/d30.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own reconciliation runs, treasury views, discrepancies and resolution cases.

## Suggested pattern
Audit CQRS, discrepancy workflow. Final implementation choices require an approved specification and ADR.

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

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
