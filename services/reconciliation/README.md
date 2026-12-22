# S29 — reconciliation

**Partially implemented, synthetic only** ([progress](../../docs/delivery/implementation-progress.md)) | Finance | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S29; functional mapping [D30](../../docs/domains/d30.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own reconciliation runs, treasury views, discrepancies and resolution cases.

## Architecture profile
**Moderate DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: audit CQRS, discrepancy workflow, outbox. Other implementation choices require an approved specification and ADR.

## Code layout
Profile-native: one module (`services/reconciliation`) with the package layout of the
[hexagonal standard](../../docs/engineering/hexagonal-architecture.md). It is not a Rich service, so the
[modular standard](../../docs/engineering/modular-service-architecture.md) does not apply, and it declares its own
infrastructure and common modules in its POM.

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
External statements, checkpoints, treasury views and resolution cases are not implemented. A schedule of routine
reconciliation exists at development level and is off by default (below).

**Upgrade order:** Wallet, Ledger and Reconciliation may be upgraded in any order, because a read
without a `limit` stays complete. A Reconciliation build that pages requires the Wallet and Ledger
that serve the orphan account listing; against older ones a run ends `FAILED`.

### Recovery runs (ADR-019 M7)

`POST /v1/reconciliation/recovery-runs` with `tenantId`, `bookId`, `incidentId` and
`checkpointSequence` (0 when nothing was restored), with the permission `reconciliation:run`. It is
refused without a valid lease, and it is bound to the epoch of that lease. On top of the money and
hold checks it reads, for each wallet, what Transactions recorded (before and after the owners), what
the Wallet states in one snapshot (`/internal/v1/wallets/{id}/recovery-evidence`) and what the Ledger
states (`.../journal-facts`), and finds:

| Finding | Meaning |
|---|---|
| `UNKNOWN_OPERATION` | An owner holds an effect of an operation that Transactions does not know |
| `INTENT_MISMATCH` | An owner holds an operation under another intent fingerprint than Transactions recorded |
| `LEGACY_UNVERIFIABLE` | An owner effect has no fingerprint, so its intent cannot be verified |
| `MISSING_EFFECT` | Transactions recorded a step (it has a receipt) whose effect the owner does not hold |
| `JOURNAL_ID_MISMATCH` | The Ledger holds another journal for an operation than the one recorded |
| `EFFECT_OF_REJECTED` | An owner holds an effect of an operation that Transactions rejected |
| `DUPLICATE_SETTLEMENT`, `SETTLEMENT_MISMATCH` | Settlement journals and reservation states disagree |
| `HOLD_DECISION_MISMATCH` | The operation that holds the decision of a hold is not the recorded one |
| `FREEZE_REGRESSION` | A freeze that this service saw the Wallet confirm is gone while the wallet is active |

A finding freezes its wallet through the `FREEZE` admission mode, in every phase, and the freeze
sequence the Wallet confirms is stored (`wallet_freeze_record`, append-only). Work that still
advances is *in flight*; blocked work is *uncertain* and counted apart; neither lets a run pass. A
recovery run is `PASSED` only with no finding, nothing in flight or uncertain, and the digest of its
evidence (a database check). An unreadable source ends it `FAILED`; a changed epoch ends it
`FAILED`. Before it reads anything the run asks the control plane for a ticket of its scope
(`POST /v1/recovery-control/incidents/{id}/runs`); a run that gets none is `FAILED`, states nothing and
never passes. Only one recovery run of an incident and a scope can be `RUNNING` (a partial unique index; a second
is refused with `RECOVERY_RUN_IN_PROGRESS`, and a run that a crash left `RUNNING` blocks the next until an operator
ends it). The run states its evidence as an `ebenyra-recovery-run/3` statement (its ticket, its counters, and the count and
digest of the pending operations that Transactions listed for the scope, those that advance and those that wait, read
also for a wallet that the Wallet forgot; ADR-024) and
hands it to the control plane with this service's own credential. The answer carries `evidenceKept` and
`evidenceReceipt`: a refusal or an outage is reported, and the run stays what it was.

**Not covered:** disagreement between the gates that the sources report (no source states its gate
to a reader), paging of the new reads (they are complete and unpaged), and operations that touch no
wallet of the scope.

### Scheduled routine reconciliation (ADR-025)

Off by default (`ebenyra.reconciliation.schedule.enabled`). A sweep runs the ordinary `run` of each scope that the deployment
lists (`schedule.scopes`, at most 200; nothing discovers scopes), as its own principal with the one permission
`reconciliation:run:routine`, only while this service holds an open lease, and one sweep at a time across instances (a unique
index, a row lease renewed before each scope and a fencing sequence). It never asks for a run ticket, states no evidence, reads
nothing that only a recovery run reads, and quarantines, lifts, reopens or compensates nothing; an architecture rule keeps the
`schedule` packages away from recovery code. Outcomes are durable (`reconciliation_sweep`, `reconciliation_sweep_scope`, migration
V12): `COMPLETE` means that each listed scope has a run, whatever it found. Metrics and alerts are in the runbook
([Scheduled routine reconciliation](../../docs/operations/disaster-recovery.md#scheduled-routine-reconciliation)). It does not
detect an undeclared restore and says nothing about scopes that are not listed.
