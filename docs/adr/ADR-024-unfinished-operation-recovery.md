# ADR-024 — Recovery of operations that were unfinished at the checkpoint

- Status: **accepted for development implementation by owner mandate of 2026-12-08. This is not G3 approval** and no
  claim about production use follows from it. Slice H1-A is built (see [Implementation status](#implementation-status));
  the other slices are not.
- Date: 2026-12-08
- Owner: Danny Sequeira
- Affects: S24 Wallet, S25 Transactions, S28 Ledger, S29 Reconciliation, the recovery control plane, the platform
  admission modes; finding H1 of [implementation-progress.md](../delivery/implementation-progress.md)
- Builds on: [ADR-019](ADR-019-recovery-architecture.md) (M6 roll forward, M7 reconciliation),
  [ADR-020](ADR-020-recovery-control-plane.md) (fence, evidence), [ADR-018](ADR-018-architecture-patterns.md)
  (hexagonal rules)

## Owner mandate

Recovery of a checkpoint that holds unfinished operations, at development level. The financial kernel stays fenced
throughout. No financial rule is invented. Whatever is ambiguous is escalated to a person. Ordinary intake is never
reopened by recovery, and the new admission mode is narrow.

## Context: the defect, traced to code

An operation that was `PENDING` at the checkpoint is `PENDING` again after Transactions is restored, and no part of
the recovery finishes it. The recovery run then counts it as in flight, so it is `INCONCLUSIVE`, its findings cannot be
quarantined and the incident cannot be authorized. The trace, verified against the code at `a986d76`:

1. **Reassertion cannot see the operation.** `JdbcRestoreRecords.recordedSteps`
   (`services/transactions/.../adapter/out/persistence/JdbcRestoreRecords.java:31-40`) selects from `step_receipt`.
   A step receipt is written only when a step is advanced (`SagaEngine.advance`, `SagaEngine.java:116-121`). An
   operation that is pending at step S has no receipt for S, even when the owner applied S after the checkpoint, so
   reassertion never sees S. `ReassertionService.run` iterates only those recorded steps
   (`ReassertionService.java:109`).
2. **"Settled" says nothing of operations.** `settled = progressed == 0 && retrying == 0`
   (`ReassertionService.java:124`) is true when the recorded steps need nothing more. It does not look at
   `money_operation`. `settle` (`ReassertionService.java:163`) writes `restore_step`, `restore_pass` and escalations and
   never advances an operation.
3. **Only the saga can advance an operation, and the saga needs an open epoch.** `money_operation` changes through
   `SagaEngine.drive` (`SagaEngine.java:65`), reached from `SagaRecoveryService`, which claims due operations as
   `AdmissionMode.REGULAR` (`SagaRecoveryService.java:42`), and from the money intake. Its steps are sent through
   `HttpSagaSteps.exchange`, which sends an effect only when the lease permits `REGULAR` (`HttpSagaSteps.java:278`).
   `FenceLease.permits(REGULAR)` is true only in `LEGACY` and `OPEN`. During `REASSERTING` no lease permits it, so the
   operation stays pending for as long as the incident is open, and the incident closes only through the reopening.
4. **The control plane accepts the pass.** `EvidenceSet.lastPass`
   (`services/recovery-control/.../domain/EvidenceSet.java:380-395`) requires only `progressed == 0`, `retrying == 0` and
   scope `ALL`; `requireReassertionFinished` (`EvidenceSet.java:168-178`) compares the escalation digest. Neither
   statement says how many operations were pending or that any was examined. This confirms the reviewer's remark.
5. **Reconciliation counts the operation as in flight.** In a recovery run
   `advancing = money.inFlight() || !open.advancing().isEmpty()` (`ReconciliationService.java:596-597`) makes the
   wallet `inFlight`; the tally increments `inFlight` (`ReconciliationService.java:478`), and
   `RecoveryRunEvidence` refuses `PASSED` or `DISCREPANCIES` when `inFlight + uncertain + inconclusive > 0`
   (`RecoveryRunEvidence.java:47-52`). The run is therefore `INCONCLUSIVE`, and the incident cannot freeze.

The behaviour fails closed today. The defect is that no governed path leads out of it.

## Options

1. **Let the saga run during `REASSERTING`.** Rejected. It needs `REGULAR`, which opens the kernel to new work and
   weakens the fence for every service.
2. **Send every pending step again through the reassertion.** Rejected as the default. A decision step (a hold, a
   binding) that is sent again may decide something that the lost history decided differently, and the absence of a
   receipt is not proof that an effect did not happen (see the owner restore cases below).
3. **Only start a later incident from a later checkpoint.** Remains the way out, but it needs such a checkpoint to
   exist, and it does not make the checkpoint with unfinished work recoverable.
4. **Read what the owners recorded, settle only what they confirm, escalate the rest: chosen.**

## Decision

Recovery of an unfinished operation is **evidence driven and read only toward the owners**. For each operation that is
`PENDING` in Transactions, in the `REASSERTING` phase, Transactions reads, from the owner of the step, the receipt that
the owner holds for the original command key of the step (`<operation>:<step>`, derived deterministically,
`MoneyOperation.commandKey`), classifies the answer, and acts as the table says. It never sends an effect to settle an
unfinished operation, and decision steps (`WALLET_HOLD`, `WALLET_BIND`) are never sent in any case.

The owner effect at a later step also confirms the earlier ones, because the live saga runs the steps in the order of
`SagaPlan`: the resolution walks the plan from the recorded step, reading evidence for each step in turn, advances
along confirmed steps and stops at the first step that is not confirmed. A step that has no owner receipt (the wallet
verification of a deposit is a read, and has none) is confirmed only by a confirmed later step.

### Classes

| Class | Definition | Action |
|---|---|---|
| `CONFIRMED` | The owner returns identity `MATCH` for the original command key: a receipt that the owner recorded for the same operation and the same intent hash, and, for a Wallet command, status `APPLIED`; for the Ledger, the journal that the posting key created. This is a lost acknowledgment: the effect happened, Transactions lost its record of it | Advance the operation exactly as the live saga would (`SagaPlan.next`, with the journal identifier that the owner holds), write the missing `step_receipt`, and continue with the next step. At `DONE` finish the operation as `SUCCEEDED`, with its reservation transition and its terminal event |
| `DEFINITIVE_REFUSAL` | `MATCH` and a stored owner `DENIED` receipt for the first step of the operation, where the existing rule `SagaPlan.mayReject` already says that a refusal proves nothing durable happened | See D2: reject under the existing rule, in the narrow case only; otherwise escalate |
| `REFUSAL_AFTER_EFFECT` | A refusal at a step that is not the first, or after another owner effect of the same operation. The live saga blocks this (`MoneyOperation.decide`) | Escalate |
| `IDENTITY_CONFLICT` | The owner holds the key for another operation or another intent (`MISMATCH`), or answers `409 OPERATION_CONFLICT` or `IDEMPOTENCY_CONFLICT` | Escalate |
| `UNCERTAIN` | No answer: unreachable, timeout, `5xx`, unreadable body, lost lease | Retry in the next pass. The pass is not settled while any operation is uncertain |
| `UNDISPATCHED` | The owner holds no receipt, and the restored record of Transactions shows no attempt at the step. Transactions can only state what its restored database says: attempts after the checkpoint were lost with the restore | Escalate (D1). Never sent |
| `MISSING_RECEIPT_UNCERTAIN` | The owner holds no receipt, and the restored record shows that the step was attempted. **The absence of a receipt is not proof that the effect did not happen**: the owner may itself have been restored to before the effect, or the effect may never have been delivered | Escalate. Never sent, never rejected |
| `COMPETING_DECISION` | A decision step that the owner reports as decided by another operation (the Wallet denial `HOLD_DECIDED`), or a reservation that another operation of the incident already settled | Escalate. Never rejected silently: the competing operation may itself be lost |
| `LEGACY` / `QUARANTINED` / `RECOVERY_BLOCKED` | The operation has no derived identity (`identity_version` is `NULL`, so its keys cannot be derived), or it is quarantined, or it was recovery-blocked before the incident | Not resolved. Recorded and escalated (legacy), or recorded and left as it is (quarantined, blocked). D4 |

`IDENTITY_CONFLICT` and `MISSING_RECEIPT_UNCERTAIN` are the cases in which an owner database was restored behind, or
in which Transactions and an owner disagree about identity. Both are escalated because the evidence cannot say which
side is true.

### State table by operation type

Steps and their order come from `SagaPlan`. Each pending step is read at its owner. `Wallet receipt` is
`GET /internal/v1/wallets/{wallet}/receipts/{commandKey}`; `Ledger journal` is
`GET /internal/v1/journals/by-posting-key/{key}`. "Not found" is `UNDISPATCHED` or `MISSING_RECEIPT_UNCERTAIN`; a
`MISMATCH` is `IDENTITY_CONFLICT`; a `UNRECORDED` receipt (older than receipt identities) is escalated as
`MISSING_RECEIPT_UNCERTAIN`; no answer is `UNCERTAIN`.

| Operation | Pending at | Owner evidence | `MATCH` and applied | `DENIED` | Not found |
|---|---|---|---|---|---|
| `DEPOSIT` | `WALLET_VERIFY` | None (a read with no effect). Read the Ledger journal of the next step | Confirmed by a confirmed `LEDGER_POST` | n/a | Escalate |
| `DEPOSIT` | `LEDGER_POST` | Ledger journal | Confirmed, take the journal id, go to `WALLET_CREDIT` | n/a | Escalate (D1) |
| `DEPOSIT` | `WALLET_CREDIT` | Wallet receipt | Confirmed, finish `SUCCEEDED` | `REFUSAL_AFTER_EFFECT`, escalate | Escalate: the Ledger holds the journal, the Wallet does not hold the credit. This is the half-done deposit that the drill produces |
| `RESERVE` | `WALLET_HOLD` | Wallet receipt | Confirmed, finish `SUCCEEDED` (reservation `RESERVED`) | `DEFINITIVE_REFUSAL`, D2 | Escalate. The hold is a decision step: never sent (D1) |
| `FINALIZE_WIN`, `FINALIZE_LOSS`, `FINALIZE_PAYOUT` | `WALLET_BIND` | Wallet receipt | Confirmed, go to `LEDGER_POST` | `HOLD_DECIDED` is `COMPETING_DECISION`; another denial is `DEFINITIVE_REFUSAL`, D2 | Escalate. The binding is a decision step: never sent |
| same | `LEDGER_POST` | Ledger journal | Confirmed, go to `WALLET_CAPTURE` | n/a | Escalate (D1) |
| same | `WALLET_CAPTURE` | Wallet receipt | Confirmed, finish `SUCCEEDED` (reservation `SETTLED_*`) | `REFUSAL_AFTER_EFFECT`, escalate | Escalate: journaled, capture not held |
| `CANCEL` | `WALLET_BIND` | Wallet receipt | Confirmed, go to `WALLET_RELEASE` | as for a finalize | Escalate. Never sent |
| `CANCEL` | `WALLET_RELEASE` | Wallet receipt | Confirmed, finish `SUCCEEDED` (reservation `VOIDED`) | `REFUSAL_AFTER_EFFECT`, escalate | Escalate |
| `REVERSE`, net above zero | `WALLET_HOLD` | Wallet receipt of the reversal hold | Confirmed, go to `LEDGER_REVERSE` | `DEFINITIVE_REFUSAL`, D2 | Escalate. Never sent |
| `REVERSE` | `LEDGER_REVERSE` | Ledger journal | Confirmed, go to capture or credit by the net, or finish when the net is zero | n/a | Escalate (D1) |
| `REVERSE`, net above zero | `WALLET_CAPTURE` | Wallet receipt | Confirmed, finish | `REFUSAL_AFTER_EFFECT`, escalate | Escalate |
| `REVERSE`, net below zero | `WALLET_CREDIT` | Wallet receipt | Confirmed, finish | `REFUSAL_AFTER_EFFECT`, escalate | Escalate |

Any operation that is `LEGACY`, `QUARANTINED` or `RECOVERY_BLOCKED` is read in no row of the table.

## Open owner decisions, and the conservative defaults of this implementation

| Id | Question | Default used by this implementation |
|---|---|---|
| D1 | May recovery send a deterministic, undispatched step (the Ledger post, a capture, a credit, a release), through the idempotent command, instead of escalating it? | **No.** Undispatched deterministic steps are escalated, not sent. Sending would be a new effect decided by recovery. The owner may later allow it for non-decision steps, with its own evidence |
| D2 | What becomes of a stored owner `DENIED` receipt? | **Escalated, not turned into `REJECTED`, except in the one case where the existing rule applies with no new decision.** That case: identity `MATCH`, status `DENIED`, the step is the first step of the operation and is `WALLET_HOLD` or `WALLET_BIND` (the steps `SagaPlan.mayReject` names), the operation has no other owner effect (the Ledger holds no journal for it), and it has a derived identity. The live saga, given the same owner answer, rejects the operation by the same rule (`MoneyOperation.decide`, `SagaPlan.mayReject`), and the owner states that no balance changed. Recovery then reaches the outcome that the operation would have reached without the restore, which is no new financial rule. Every other denial is escalated. The owner may choose to escalate this case as well; that is a one-line change of the class table |
| D3 | Outbox events of operations finished in recovery | See the finding below. **Default: a finished operation appends its normal terminal event once, in the transaction that finishes it.** Open before a broker exists |
| D4 | Operations that were recovery-blocked before the incident | **Never unblocked by recovery.** They are recorded and left as they are. Unblocking stays with the governed resume of ADR-019 |
| D5 | Does an escalation of an unfinished operation keep the incident ineligible? | **Yes.** An escalated operation is unresolved. The control plane will not count a review of an `OPERATION_UNRESOLVED` escalation as resolving it, so the incident stays ineligible until a later pass finishes the operation, or a new incident is started from another checkpoint. Today an escalation can be cleared by a review of the authorities; for operations this slice-level default is stricter and is built in slice H1-C |

### Finding for D3: outbox events and idempotent consumers

Recorded from the code, not assumed:

- The event identifier is random. `Outbox.append` writes `event_id = UUID.randomUUID()`
  (`libs/platform/.../Outbox.java`, the `eventId` parameter). It is not deterministic, so two appends of the same fact
  have different identifiers.
- The natural key of a terminal fact is stable: aggregate `MoneyOperation`, the operation id, the event type
  (`MoneyOperationCommitted` or `MoneyOperationRejected`) and `aggregate_version` 1
  (`OutboxOperationEvents.java`). `outbox_event` has no unique constraint on it: `V1__transactions.sql:75-90` declares
  only the primary key of `event_id`.
- No publisher and no consumer exist. [ADR-015](ADR-015-transport.md) says rows are retained until the first real
  cross-service consumer and that "consumers must use an inbox with deduplication; no exactly-once transport
  assumption". No consumer contract exists to prove that consumers deduplicate by the natural key.

Consequence. An operation that committed before the restore may already have had its terminal event recorded, and the
recovery then appends a second one with another identifier. Nothing consumes the table today, so no duplicate is
observed; a future consumer must deduplicate on `(aggregate_id, event_type, aggregate_version)`, not on `event_id`.
The conservative choice is to append the event once when recovery finishes the operation, because a missing terminal
fact is worse than a duplicate that every consumer already has to tolerate. This is recorded as open under D3: before a
broker exists the owner should decide either a unique natural key on the outbox, or a deterministic event identifier.
This slice changes neither.

## Admission mode `RESOLVE`

`AdmissionMode.RESOLVE` is added to the platform (`libs/platform`). It is admitted:

- in the application: `FenceLease.permits(RESOLVE)` is true only when the signed phase is `REASSERTING`, and
  `JdbcAdmissionGate` also requires the gate row of the service to be `REASSERTING`, exactly as for `REASSERT`;
- in the database: `recovery_assert_admitted()` of Transactions (migration `V10__resolve_admission.sql`) refuses
  `RESOLVE` unless the gate row is `REASSERTING` and the lease phase carried by the admission value is `REASSERTING`.
  No table names `RESOLVE` yet: the triggers that do come with the table that uses it (slice H1-B), so that no write
  is admitted by this migration alone.

`RESOLVE` is not `REGULAR` and not `INTAKE`: it never opens intake, never creates an operation or a reservation, and a
service in `OPEN` or `RECONCILING` refuses it. In slice H1-B it will be the only mode under which Transactions may
advance, finish, escalate or record the resolution of an operation during recovery, by these writes only: `step_receipt`
and `money_operation` advance or finish (only from `PENDING`), the reservation transition of that finish, the terminal
outbox event, `restore_operation`, and escalations. It sends nothing to an owner except the read probes below.

## Read-only owner probes

Slice H1-A builds them. They are reads: they use a read-only transaction, write nothing and are idempotent. They are
answered in every recovery phase, as a reading class, because they change nothing (the fence refuses writes; reading is
what a reconciliation also does).

- Wallet: `GET /internal/v1/wallets/{wallet}/receipts/{commandKey}?tenantId&bookId&operationId&intentHash`. The answer is
  `{commandKey, identity, operationId, intentHash, receipt}`. `receipt` is the stored receipt document, unchanged (the
  same body that the command returned). `identity` is `MATCH` when the key was recorded for the named operation, intent
  and wallet; `MISMATCH` otherwise; `UNRECORDED` when the receipt predates receipt identities. In the last two cases
  `receipt` is absent, because the receipt of another command proves nothing about this one. A key with no receipt is
  `404`.
  To make the identity answerable, `command_receipt` gains `operation_id` and `intent_hash`
  (`V9__receipt_identity.sql`), written in the transaction that creates the receipt, before the response is stored; the
  receipt is immutable afterwards. Receipts older than the migration are `UNRECORDED` and are never guessed.
- Ledger: `GET /internal/v1/journals/by-posting-key/{key}?tenantId&bookId&operationId&intentHash`. The journal is the
  receipt of a posting. The answer is `{postingKey, identity, operationId, intentHash, journal}`, with the same rules.
  The `journal` row already stores the operation and the intent fingerprint, so no migration is needed.
- Credentials. Neither endpoint reuses `wallet:read` or `ledger:read`, and Reconciliation holds neither of the new
  permissions. A narrow permission is added: `wallet:receipt:read` and `ledger:receipt:read`, granted in the service
  configuration to the `transactions` caller only. Reconciliation (`wallet:audit`, `ledger:read`), the player account
  caller and every other caller receive `403`. A receipt discloses command keys and intent fingerprints, which
  Reconciliation does not need to read to do its work.

## The record of a resolution (slice H1-B, designed here)

An append-only table `restore_operation` in the Transactions database, one row per examined operation and pass:
incident, epoch, pass, operation id, the step at which the operation was examined, the class, the action
(`ADVANCED`, `FINISHED`, `ESCALATED`, `RETRY`, `LEFT_AS_IS`), the digest of the owner answer that the decision rested on,
and the time. It has the append-only trigger (`reject_mutation`), a no-truncate trigger, and an admission trigger that
accepts `RESOLVE` only. Nothing is updated or deleted; a later pass appends a new row.

## Completeness rule (slices H1-B and H1-C, designed here)

A pass is evidence that every pending operation was examined, not only that the recorded steps are quiet:

- **`pass/2`** (`ebenyra-recovery-reassertion-pass/2`) adds three fields to `pass/1`: `inventory-count`, the number of
  `PENDING` operations of the covered scope that Transactions held when the pass began; `inventory-digest`, the SHA-256
  of their sorted identifiers; and `examined`, how many of them have a row in `restore_operation` for this pass. The
  control plane refuses a last pass whose `examined` differs from `inventory-count`.
- **`operation/1`** (`ebenyra-recovery-operation/1`) states, for one operation of one pass: incident, epoch, pass,
  operation id, class, action and the digest of the owner answer. The control plane refuses a pass for which it does not
  hold exactly one `operation/1` per identifier of the inventory (it receives the identifiers through the same
  statements; the digest is checked, not trusted), and it counts each class other than `CONFIRMED`-and-finished as an
  escalation (D5).
- **Reconciliation `run/3`** (`ebenyra-recovery-run/3`) adds the `pending-operations-digest`: the digest of the
  identifiers of the operations that Transactions lists as pending in the scope when the run reads it. The control
  plane compares it with the set that the last pass left unresolved. The existing rule is unchanged: a pending operation
  makes the run `INCONCLUSIVE` (`RecoveryRunEvidence.java:47-52`); the digest only shows that no operation appeared or
  disappeared between the pass and the run.
- A `pass/1` and a `run/2` are legacy statements for this purpose: as for `run/1` before them, they never end
  reassertion of an incident that needs these checks.

## Consequences

- A checkpoint with unfinished operations can reach an authorizable state only when every unfinished operation is either
  confirmed by its owner and finished, or rejected under the existing rule in the narrow D2 case; everything else stays
  escalated and the incident stays ineligible (D5).
- The recovery sends nothing new to an owner. The only additions toward the owners are reads.
- Receipt identities exist from migration `V9` of the Wallet on. A checkpoint older than that has `UNRECORDED` Wallet
  receipts, and the operations that rest on them are escalated, never confirmed. At development level this is
  acceptable; it needs a decision before any data that predates the identities is recovered.
- The same fence, the same two-of-two signing and the same quarantine apply. `RESOLVE` does not change them.

## Risks and rollback

| Risk | Treatment |
|---|---|
| A resolution advances an operation on a receipt of another command | The identity (`operationId`, `intentHash`, and for the Wallet the wallet) is compared by the owner; `MISMATCH` carries no receipt; the owner never infers an identity for an old receipt |
| `RESOLVE` is mistaken for permission to send | The mode admits writes of Transactions only, to named tables, and the probes are reads; there is no write endpoint for it at an owner |
| A confirmed chain reaches `DONE` on a partly lost history | Every step of the chain needs its own owner evidence, except steps without a receipt, which a later confirmed step proves |
| Duplicate terminal outbox events | D3 finding: consumers must deduplicate by the natural key; recorded as open |

Rollback of slice H1-A: remove the endpoints, the permission lines and the `RESOLVE` mode. The two migrations are
additive (two nullable columns, and a function that accepts one more mode that no trigger names); a forward migration
removes them. Nothing in this slice changes how an operation advances.

## Implementation status

| Slice | Content | State |
|---|---|---|
| H1-A | This ADR; `AdmissionMode.RESOLVE` in the platform and the Transactions gate function; read-only receipt endpoints of the Wallet and the Ledger with the narrow permissions and the receipt identity of the Wallet | built, tested (see implementation-progress) |
| H1-B | Transactions: the resolution service, `restore_operation`, the classification, `RESOLVE` triggers, the new reassertion report | not built |
| H1-C | Control plane `pass/2`, `operation/1`, escalation review rule of D5; Reconciliation `run/3` | not built |
| H1-D | The drill with an unfinished operation (`FullRecoveryScenarioIT`), the runbook and the known-limits row | not built |

## Approval

Accepted for development implementation by the owner mandate of 2026-12-08. G3 approval is pending. D1 to D5 stay open
for the owner and the defaults above are the ones in force until the owner decides.
