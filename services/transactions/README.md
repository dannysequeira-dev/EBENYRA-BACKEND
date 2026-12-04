# S25 — transactions

**Partially implemented, synthetic only** ([progress](../../docs/delivery/implementation-progress.md)) | Finance | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S25; functional mapping [D27](../../docs/domains/d27.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own multi-product monetary intent, state and compensation.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: persisted orchestrated monetary saga, state machine, idempotency, outbox. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
MoneyOperation; MoneySaga; MoneyReservationRef; CompensationPlan; IdempotencyRecord; OperationReceipt.

Private logical DB: `db_transactions`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: AuthorizeStake; CaptureStake; CreditPayout; DebitCasinoRound; CreditCasinoWin; ReverseMoneyOperation; GetOperationState.

Published events: MoneyOperationReserved; MoneyOperationCommitted; MoneyOperationRejected; MoneyOperationReversed.

Collaborators: wallet; ledger; cashier; wager-order; settlement; casino-adapter. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Idempotency key and request hash; traceable monotonic transitions; explicit accounting sequence.

Unknown timeout -> status lookup and recovery; never authorize arbitrary direct wallet credit.

A decision that the Wallet refuses ends rejected and returns the reservation to `RESERVED`. After a restore that forgot an earlier decision, every later decision is refused the same way: the reservation stays out of expiry and rejected rows accumulate until reconciliation reports it ([ADR-019](../../docs/adr/ADR-019-recovery-architecture.md#refused-decisions-leave-transactions-out-of-step)).

## Recovery fence
Every change of this service's financial tables is admitted under a gate that follows the state of the external recovery control plane ([ADR-020](../../docs/adr/ADR-020-recovery-control-plane.md#the-fence-in-the-four-services)). The service refuses with a retryable 503 while it is fenced, without a valid lease, or in another epoch; the database refuses a write that skipped admission. The configuration for it is required, and nothing disables it.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.

### Recovery after a restore (ADR-019 M6)

`POST /v1/money/restore/reassertions` (`money:restore:reassert`) takes `incidentId` and, optionally,
one `tenantId` and `bookId`. It sends the steps that have a receipt again to the Ledger and then the
Wallet, as `REASSERT` commands (header `Ebenyra-Recovery-Mode`), and repeats until a pass applies
nothing new and has nothing left to retry. Each outcome (`APPLIED`, `ALREADY_APPLIED`, `RETRY`, `ESCALATED`), each pass (with its scope) and each escalation is
kept and stated to the control plane as evidence; a run that is interrupted resumes with the next pass
number. It needs the reassertion phase, and it cannot tell an effect that it applied from one that the
owner already held. Records without an identity version (older than derived identities) are never
sent: they are escalated. A step with no answer is retried, a refusal is retried while the pass progressed and escalated by a pass without progress, and an escalation that a later pass made unnecessary is superseded by a resolution. The incident must be the one of the lease, and a call without a scope needs `money:restore:reassert:all`.

`POST /v1/money/restore/quarantine` (`money:restore:quarantine`, reconciling phase) takes `incidentId`
and findings of a recovery run, each with its category (`OPERATION`, `RESERVATION`, `LEGACY`), subject,
expected operation and intent fingerprint, which must equal the proposal that a reconciliation run derived for the
finding. It is applied only after the control plane kept it. A quarantined subject can be completed only by that
intent. No shipped credential holds either permission.
