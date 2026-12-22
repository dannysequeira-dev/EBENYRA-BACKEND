# S25 — transactions

**Partially implemented, synthetic only** ([progress](../../docs/delivery/implementation-progress.md)) | Finance | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S25; functional mapping [D27](../../docs/domains/d27.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own multi-product monetary intent, state and compensation.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: persisted orchestrated monetary saga, state machine, idempotency, outbox. Other implementation choices require an approved specification and ADR.

## Code layout (ADR-026)
Modular Rich DDD ([standard](../../docs/engineering/modular-service-architecture.md#materialized-layout-spec-008)). Modules under `services/transactions/`:

| Module | Content |
|---|---|
| `transactions-domain/transactions-domain-core` | Entities, value objects, events and pure rules |
| `transactions-domain/transactions-domain-service` | Input, output and data access ports, application DTOs, use cases |
| `transactions-application` | REST controllers, recovery and reservation-expiry workers, backlog gauges |
| `transactions-dataaccess` | JDBC adapters, persisted rows and their mappers, outbox adapter |
| `transactions-integration` | HTTP clients of the owners and the control plane, the protection guard and the money metrics |
| `transactions-container` | Composition root, entry point, `transactions.yml`, Flyway migrations; the only executable (`ebenyra-transactions`) |

The saga engine and the unfinished-operation resolver are in `domain.service.saga`.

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

Each pass also resolves the operations that were unfinished at the checkpoint (ADR-024, slice H1-B): for every
operation without a final outcome it reads, read only, the receipt that the Wallet stored or the journal that the Ledger
created for the original command key of the step (`wallet:receipt:read`, `ledger:receipt:read`), and in one transaction
admitted as `RESOLVE` it finishes what the owners confirm, rejects only a stored refusal of the first hold or binding
under the existing rule, and records everything else in `restore_operation` and escalates it (`UNFINISHED_<class>`).
It sends nothing to an owner, and the absence of a receipt is never read as proof that an effect did not happen. The
report adds `inventoryCount`, `examined` and `unfinishedAfter` of the last pass.

Since slice H1-C each pass is stated to the control plane as `ebenyra-recovery-reassertion-pass/2` (its inventory of
unfinished operations, the digest of their lines, how many were examined and how many are left) and as one
`ebenyra-recovery-operation/1` per examined operation (class, step before and after, digest of the owner answers), the
operations first. An operation that must be read again counts as a step to retry in the statement, so that a pass that
retries nothing examined every operation it began with. The control plane does not accept the end of reassertion
without them (ADR-024).

`POST /v1/money/restore/incidents/{incidentId}/quarantines/{findingId}/lift` (`money:restore:lift`, which no shipped
credential holds; reconciling phase only) records the governed lift of a quarantine (ADR-021) with the `tenantId`, the
`bookId` and the proof that the control plane returned. This service verifies the two approvals and the authorization itself,
against its own roots, minimum trust version and state key, compares the request with its quarantine field by field, and
checks that the one operation that may complete the subject succeeded with exactly the recorded intent; the database
proves it again (`quarantine_lift`, mode `LIFT`, invoker-rights trigger). The lift is an append-only record: it changes the
reported status of the quarantine (`GET /v1/money/restore/quarantines/{findingId}?tenantId=&bookId=`, scoped, `ACTIVE` or `LIFTED`) and nothing the
guard reads, so it moves no balance and never lets another decision through. Calling it again repairs an interruption.

`POST /v1/money/restore/quarantine` (`money:restore:quarantine`, reconciling phase) takes `incidentId`, the `tenantId`
and `bookId` of the findings (the credential must cover that scope, otherwise 403, and the control plane requires it to
be the scope of the run that named the finding) and findings of a recovery run, each with its category (`OPERATION`,
`RESERVATION`, `LEGACY`), subject, expected operation and intent fingerprint, which must equal the proposal that a
reconciliation run derived for the finding. The control plane keeps a quarantine only while the incident reconciles and
only for a finding of the newest run of its scope that has discrepancies. This service applies it only after the control
plane kept it, and then states to the control plane that it applied it (`quarantine-applied`): an incident is not
eligible while a kept quarantine has no such statement. If the call is interrupted between the steps, calling it again
with the same findings completes them; nothing forces that call and nothing detects that it was not made, except that
the incident then never becomes eligible. A control plane that answers 5xx or does not answer is reported as
retryable (`UNAVAILABLE`), and only its own refusal is a conflict (`QUARANTINE_NOT_KEPT`).

What a quarantine enforces differs by category. An `OPERATION` or `LEGACY` quarantine refuses the same operation
identity with another payload than the recorded intent (`IDEMPOTENCY_CONFLICT`). A `RESERVATION` quarantine is completed
only by the recorded operation identifier: another decision about the stake is refused
(`RESERVATION_UNDER_RECOVERY`), but the quarantine itself does not compare the intent of that operation. The intent is
enforced by the idempotency check of the operation, which refuses the same key with another payload. No shipped
credential holds either permission.
