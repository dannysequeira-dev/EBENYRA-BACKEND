# ADR-024 — Recovery of operations that were unfinished at the checkpoint

- Status: **accepted for development implementation by owner mandate of 2026-12-08. This is not G3 approval** and no
  claim about production use follows from it. Slices H1-A, H1-B, H1-C and H1-D are built (see
  [Implementation status](#implementation-status)). **H1 is resolved at development level for what the tests of
  [Slice H1-D as built](#slice-h1-d-as-built) prove, and not beyond it. D1 to D5 were decided by the owner on 2026-12-10: the
  conservative defaults are the decisions (see [Owner decisions of 2026-12-10](#owner-decisions-of-2026-12-10)).**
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
| D5 | Does an escalation of an unfinished operation keep the incident ineligible? | **Yes.** An escalated operation is unresolved. The control plane does not count a review of an escalation whose reason starts with `UNFINISHED_` as resolving it, so the incident stays ineligible until a later pass finishes the operation, or a new incident is started from another checkpoint. An ordinary escalation can still be cleared by a review; for operations this default is stricter. Built in slice H1-C (see [Slice H1-C as built](#slice-h1-c-as-built)) |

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

**Note of 2026-12-24 (Spec 011 D011-15).** The finding above describes the code of that date. The identifier is now
derived, the natural key is unique in the four financial outboxes and a generic inbox exists; see
[the RB-7 evidence](../../specs/011-odds-pricing-realtime/evidence/c1-rb7.md#closure-under-d011-15).

## Admission mode `RESOLVE`

`AdmissionMode.RESOLVE` is added to the platform (`libs/platform`). It is admitted:

- in the application: `FenceLease.permits(RESOLVE)` is true only when the signed phase is `REASSERTING`, and
  `JdbcAdmissionGate` also requires the gate row of the service to be `REASSERTING`, exactly as for `REASSERT`;
- in the database: `recovery_assert_admitted()` of Transactions (migration `V10__resolve_admission.sql`) refuses
  `RESOLVE` unless the gate row is `REASSERTING` and the lease phase carried by the admission value is `REASSERTING`.
  No table names `RESOLVE` in that migration: the triggers that do came with the table that uses it
  (slice H1-B, migration `V11__resolve_unfinished_operations.sql`), so that no write is admitted by `V10` alone.

`RESOLVE` is not `REGULAR` and not `INTAKE`: it never opens intake, never creates an operation or a reservation, and a
service in `OPEN` or `RECONCILING` refuses it. Since slice H1-B it is the only recovery mode under which Transactions
advances, finishes or records the resolution of an operation (the escalation of what is not resolved stays with the
reassertion mode, see [Slice H1-B as built](#slice-h1-b-as-built)), by these writes only: `step_receipt`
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

## Completeness rule (designed here, built in slice H1-C)

A pass is evidence that every pending operation was examined, not only that the recorded steps are quiet. This is the
design; [Slice H1-C as built](#slice-h1-c-as-built) states the exact fields and rules, and where they differ from this
text (the inventory digest covers the lines `operation:stepBefore:class:stepAfter`, not only the identifiers, and an
operation statement carries no action):

- **`pass/2`** (`ebenyra-recovery-reassertion-pass/2`) adds four fields to `pass/1`: `inventory-count`, the number of
  `PENDING` operations of the covered scope that Transactions held when the pass began; `inventory-digest`;
  `unfinished-after`; and `examined`, how many of them have a row in `restore_operation` for this pass. The control
  plane refuses a last pass whose `examined` differs from `inventory-count`.
- **`operation/1`** (`ebenyra-recovery-operation/1`) states, for one operation of one pass, where it stood, where the
  evidence led it, its class and the digest of the owner answers. The control plane refuses a pass for which it does not
  hold exactly the `operation/1` statements that recompute the inventory digest (the digest is checked, not trusted).
- **Reconciliation `run/3`** (`ebenyra-recovery-run/3`) adds `pending-operations` and `pending-operations-digest`: the
  count and the digest of the identifiers of the operations that Transactions lists as pending in the scope when the run
  reads it. The control plane compares them with the set that the last pass left unresolved. The existing rule is
  unchanged: a pending operation makes the run `INCONCLUSIVE` (`RecoveryRunEvidence.java:47-52`) unless a discrepancy
  was found; the digest shows that no operation appeared or disappeared between the pass and the run.
- A `pass/1` and a `run/2` are legacy statements for this purpose: as for `run/1` before them, they never end
  reassertion, and never count at the freeze, of an incident with a declared restore.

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
| H1-B | Transactions: the resolution service, `restore_operation`, the classification, `RESOLVE` triggers, the new reassertion report | built, tested (see [Slice H1-B as built](#slice-h1-b-as-built) and implementation-progress) |
| H1-C | Control plane `pass/2`, `operation/1`, the escalation rule of D5; Reconciliation `run/3`; Transactions states `pass/2` and `operation/1` | built, tested (see [Slice H1-C as built](#slice-h1-c-as-built) and implementation-progress) |
| H1-D | The drill recovers the original checkpoint that holds an unfinished operation (`FullRecoveryScenarioIT`), the matrix tests, the runbook and the known-limits rows | built, tested (see [Slice H1-D as built](#slice-h1-d-as-built) and implementation-progress) |

## Slice H1-B as built

What the code does, stated from the code and the tests of `services/transactions` and `UnfinishedResolutionIT`. Where it
differs from the design above, or goes further than the table, the difference is stated here.

- **Classifier.** `UnfinishedClassifier` (domain, pure) walks `SagaPlan` from the step at which the operation stands, asks
  the owner of each step in turn (at most once per step), goes on past a confirmed step and stops at the first one that
  is not. The wallet verification of a deposit is not asked: a confirmed later step confirms it, and its receipt is
  written with the wallet identifier as its reference, as the live saga writes it. The classes are those of the table.
  The restored record shows an attempt when `attempts` is above zero at the step where the operation stood; with none,
  an absent receipt is `UNDISPATCHED`, otherwise `MISSING_RECEIPT_UNCERTAIN`. Both are escalated and never sent.
  `DEFINITIVE_REFUSAL` needs: identity `MATCH`, a stored `DENIED`, the first step of the operation, a hold or a binding
  (the steps that `SagaPlan.mayReject` names), no confirmed step before it, a derived identity, and, for a finalization
  or a reversal, the Ledger answering that it holds no journal for the operation. A Ledger journal that exists makes it
  `REFUSAL_AFTER_EFFECT`; no Ledger answer makes it `UNCERTAIN`. A binding denied `HOLD_DECIDED` is
  `COMPETING_DECISION`.
- **Probes.** `OwnerReceipts` (port) and `HttpOwnerReceipts` (adapter) call the two read endpoints of slice H1-A with the
  credential that Transactions already holds. They send only `GET`, no epoch header and no recovery mode, refuse to run
  inside a transaction and never throw for a failed exchange: a missing answer is `Unavailable`. Only the owner's own
  `404 NOT_FOUND` is "not found"; `409 OPERATION_CONFLICT` and `IDEMPOTENCY_CONFLICT` are an identity conflict.
- **Resolver.** `UnfinishedOperationResolver`, called by `ReassertionService` once per pass after the recorded steps were
  sent. It takes the inventory (every `PENDING` operation of the covered scope, blocked or not) in one snapshot, reads the
  owners outside any transaction, and writes the conclusion of each operation in one transaction admitted as `RESOLVE`.
  It has no `SagaSteps` dependency, so it cannot send an effect, and it never sends a hold or a binding.
- **Compare-and-set.** Every write is conditional on `status = PENDING`, the observed step, the observed `attempts` and
  `NOT recovery_blocked`, and a move also takes `lease_epoch` beyond that of any saga that was running, so that a late
  record of that saga (`RECORD` is admitted in every phase) matches no row. A conclusion that changes nothing is
  recorded only after a locking read of the same condition. A lost compare-and-set rolls the whole transaction back, the
  operation is not counted as examined, and the pass is not settled: it is read again in the next pass.
- **What is written for each class.** `CONFIRMED` to the end of the plan: for each confirmed step in order one move
  (the database allows only the steps of the plan), its `step_receipt` (`ON CONFLICT DO NOTHING`), then at `DONE` the
  reservation transition, the normal terminal outbox event once (D3 default) and `restore_operation`.
  `DEFINITIVE_REFUSAL`: the rejection by the existing rule, the reservation returned as the saga returns it, the normal
  `MoneyOperationRejected`, and `restore_operation`. **A confirmed prefix is kept even when the walk then stops
  at a step that is not confirmed** (for example a finalization whose binding the Wallet holds and whose journal is
  absent is moved to `LEDGER_POST` and escalated there, and a deposit whose journal exists and whose credit does not
  is moved to `WALLET_CREDIT` and escalated there); this follows "advances along confirmed steps and stops at the first
  step that is not confirmed", and the table of the task of slice H1-B said that every other class writes only
  `restore_operation`, so this is the one place where the code goes beyond that text. The row says `ADVANCED` in that
  case and its class is that of the stop. Every other class writes `restore_operation` only.
- **Competing reservation.** If the reservation is not in the state that the finishing transition starts from, the
  transaction is rolled back and `COMPETING_DECISION` is recorded and escalated instead.
- **Escalations** are not written in the `RESOLVE` transaction. The resolver returns them and `ReassertionService.settle`
  raises them in its own `REASSERT` transaction, through `RestoreRecords.raise`, so the existing escalation statements
  and the existing digest are used, and `recovery_escalation` still accepts `REASSERT` only. The reason is
  `UNFINISHED_<class>`; `LEGACY`, `REFUSAL_AFTER_EFFECT`, `IDENTITY_CONFLICT`, `UNDISPATCHED`,
  `MISSING_RECEIPT_UNCERTAIN` and `COMPETING_DECISION` are raised. `UNCERTAIN` is retried and not raised.
  `QUARANTINED` and `RECOVERY_BLOCKED` are recorded and left as they are (D4). A crash between the two transactions
  loses nothing: the next pass reads the same evidence and raises the same escalation (it is idempotent by its derived
  identifier). An operation that a pass ends is superseded by an appended resolution of its `UNFINISHED_` escalations
  only; escalations of recorded steps are never superseded by it.
- **`restore_operation`** (`V11`): `incident_id`, `epoch`, `pass`, `operation_id`, `scope` (`tenant.book`), `type`,
  `step_before`, `step_after`, `class`, `action` (`ADVANCED`, `FINISHED`, `REJECTED`, `ESCALATED`, `RETRY`, `LEFT_AS_IS`),
  `receipts_digest` (SHA-256 of the answers that were read, one line per step) and `recorded_at`; unique
  `(incident_id, pass, operation_id)`, append only, no truncate, admitted under `RESOLVE` only. `nextPass` is now the
  largest pass of `restore_pass` **and** `restore_operation`, plus one, so that a pass interrupted after it examined
  operations resumes with the next number instead of colliding.
- **Gate.** `V11` lets `RESOLVE` (gate row `REASSERTING` and lease phase `REASSERTING`, from `V10`) update
  `money_operation` and `reservation` and insert `step_receipt` and `outbox_event`. It inserts no operation, reservation,
  intent decision or resume request (no insert trigger names it). `REASSERT` was removed from those four tables: nothing
  in a reassertion changed them (verified by `grep` and by the full gate), and the ADR says that `RESOLVE` is the only
  recovery mode that advances an operation.
- **Report.** `POST /v1/money/restore/reassertions` also answers `inventoryCount`, `examined` and `unfinishedAfter` of the
  **last** pass. `settled` is now: the last pass applied nothing new, had nothing to retry, moved no operation, examined
  every operation that it began with, and none was `UNCERTAIN`. **An escalated operation does not unsettle a pass**: it
  is examined and recorded, and `unfinishedAfter` says that it is still unfinished (the existing escalations of recorded
  steps behave the same). Whether an unfinished operation blocks the incident is slice H1-C (D5). The statement
  `ebenyra-recovery-reassertion-pass/1` is unchanged.
- **Second defect, found while tracing.** The Wallet answers a denial of a reasserted effect as `503 REASSERT_DEFERRED` and
  does not record it. `HttpSagaSteps` classified every `503` as `Unknown`, so such a step was retried for twelve passes
  and never escalated. It is now a refusal (reason: the Wallet's denial when it states one, else `REASSERT_DEFERRED`),
  which the existing rule retries while the pass progressed and escalates when it did not. The Wallet still does not
  record the denial. `HttpSagaStepsTest` failed twice before the change and passes after it.

What slice H1-B did **not** do, and did not claim (as of that slice; the control plane, D5 and Reconciliation items below
are built in slice H1-C, see the next section): the control plane has no `pass/2`, `operation/1` or run/3, so it does
not yet refuse a last pass whose `examined` differs from the inventory, and an `UNFINISHED_` escalation can still be cleared
by the existing review of escalations (D5 is not enforced); Reconciliation still counts a pending operation as in flight, as
before; the drill `FullRecoveryScenarioIT` was changed only as far as its old finding required (see the next paragraph) and
was not redesigned (slice H1-D); the reservation check for a competing decision is the failed
finishing transition of Transactions' own reservation and the Wallet's `HOLD_DECIDED`, not a search of the other
operations of the incident; the journal identifier that a confirmed Ledger step carries is not compared with the one that
the Wallet recorded in its receipt; and the interrupted-pass test calls the resolver directly and restarts Transactions, it
does not kill a process in the middle of a pass.

The full gate showed that the drill `FullRecoveryScenarioIT` asserted the defect: the operation that was unfinished at its
first checkpoint (the Ledger journal exists, the Wallet applied the credit after the checkpoint) stayed `PENDING`, the
recovery run was `INCONCLUSIVE` with one wallet in flight, the quarantine was refused (`QUARANTINE_NOT_KEPT`) and the incident
was stuck, so the drill declared a second incident against a later checkpoint. With slice H1-B the operation is
resolved as `CONFIRMED` and finished while the incident is open, the run is `DISCREPANCIES` (nothing in flight, one
discrepant wallet), and the quarantine of its finding is kept. The assertions were changed to that, with the comments, and
nothing else of the drill. (Superseded by slice H1-D: the second incident was then deleted and the drill recovers the original
checkpoint. See [Slice H1-D as built](#slice-h1-d-as-built).) The drill is not the evidence for the cases that are still
escalated; `UnfinishedResolutionIT` is.

## Slice H1-C as built

What the code does, stated from the code and the tests of `services/recovery-control`, `services/transactions`,
`services/reconciliation` and the real-control-plane test `RealUnfinishedOperationIT`. Where it differs from the design
above, the difference is stated here. The migration is `V10__examined_operations.sql` of the control plane (its last was
`V9`; the `V10` and `V11` of Transactions are another service's).

**The statements.** All are canonical statements bound to the incident and the epoch, submitted by Transactions or
Reconciliation with their own credential, parsed strictly (exact field names in exact order, numbers without sign or
leading zero, 64 lowercase hexadecimal digests, names of `[A-Za-z0-9._+-]{1,64}`), and kept under a key that their
content fixes. Two bounds are technical and need an owner decision: at most 100,000 operations in the inventory of a
pass, `unfinished-after` and `pending-operations` (`EvidenceLimits.MAX_OPERATIONS`); and the existing limits on the
bytes of an incident (each operation is a statement of its own, about 450 bytes).

| Statement | Fields after `incident` and `epoch` | Kept under | Accepted in |
|---|---|---|---|
| `ebenyra-recovery-reassertion-pass/2` | the six of `pass/1`, then `inventory-count`, `inventory-digest`, `unfinished-after`, `examined` | `pass/<n>` (as `pass/1`) | `REASSERTING` |
| `ebenyra-recovery-operation/1` | `pass`, `operation`, `scope`, `type`, `step-before`, `step-after`, `class`, `receipts-digest` | `operation/<pass>/<operation>` | `REASSERTING`, from Transactions only |
| `ebenyra-recovery-run/3` | the fields of `run/2`, then `pending-operations`, `pending-operations-digest`, then the findings | `scope/run-id` (as `run/2`) | `RECONCILING` and awaiting, from Reconciliation only |

`inventory-digest` is the SHA-256 of the lines `operation:stepBefore:class:stepAfter` of the operations that the pass
examined, sorted and joined by line feeds; `pending-operations-digest` is the SHA-256 of the sorted operation
identifiers, a line each. The digest of nothing (SHA-256 of the empty string) is the only digest of a count of zero. An
operation is at `DONE` exactly when its class is `CONFIRMED`; it is **terminal** when `CONFIRMED` or
`DEFINITIVE_REFUSAL`. The statement carries no action: terminal and class say what the action was. A `pass/2` that
applied nothing and has nothing to retry must have examined every operation that it began with (refused at the
submission, and by a CHECK). To make that true for the real statements, Transactions counts in `retrying` of the
statement, besides the steps to send again, every operation that it must read again (not examined, or without an
answer); its own `ReassertionService.Report.retrying` is unchanged.

**The summary and the migration.** `V10` adds nullable summary columns to `incident_evidence`: `run_pending_count`,
`run_pending_digest`; `pass_inventory_count`, `pass_inventory_digest`, `pass_unfinished_after`, `pass_examined`;
`op_scope`, `op_type`, `op_step_before`, `op_step_after`, `op_class`, `op_receipts_digest` (the operation and its pass
reuse `cmd_operation` and `pass_no`). A kept `pass/1` and a kept `run/2` keep NULL in them and are read as they always
were: a `pass/1` has no examination and a `run/2` has no pending operations. The version column of a run stays 2 for a
`run/3` (it says that the run holds a ticket and states counters); its pending columns say that it is a `run/3`.
CHECKs: the pending columns are both null or both set, bounded and the digest of nothing for a count of zero; the
inventory columns are null together and belong to a pass, with `examined` not above the inventory, and a pass with
`progressed = 0` and `retrying = 0` examined all of it; an operation states every field, a known class and known steps,
and is at `DONE` exactly when `CONFIRMED`; one `operation/1` per incident, pass and operation (unique index); and the
item type check now refuses a type that it does not know (the earlier one had no case for it and let it pass). The
CHECKs bind the columns to each other, not to the body, as in `V6` and `V7`; no decision parses a body again.

**The completeness rule, as built** (`EvidenceSet`). With a declared restore, which in practice is every incident that
reaches reassertion (`RecoveryIncident` carries a declaration from `RESTORING` on; "declared" is a declaration that is
present, and one that names nothing restored counts):

1. `requireReassertionFinished` (to leave `REASSERTING`), and again the freeze, require that the last pass is a `pass/2`
   with `examined` equal to `inventory-count`; that the kept `operation/1` statements of that pass are as many as the
   inventory and recompute its digest; that none is `UNCERTAIN`; that none is terminal or moved (`step-after` other
   than `step-before`), because a pass that changed something is followed by one that finds it quiet; that
   `unfinished-after` is the number of operations left; and that every operation of a class that Transactions escalates
   (`REFUSAL_AFTER_EFFECT`, `IDENTITY_CONFLICT`, `UNDISPATCHED`, `MISSING_RECEIPT_UNCERTAIN`, `COMPETING_DECISION`,
   `LEGACY`) has an escalation that stands for that operation. An operation that is left as it is (`QUARANTINED`,
   `RECOVERY_BLOCKED`) is not escalated by Transactions (D4) and needs none.
2. **`pass/1` is refused with a declared restore** (`EVIDENCE_INCOMPLETE`, naming `pass/1`), never read as a pass that
   examined operations. Without a declaration (only a unit of the domain can build one) it is read as before.
3. At the freeze, for every scope that has a newest run or in which the last pass left an operation unfinished, the
   newest run must be a `run/3` whose pending count and digest are those of the operations that the last pass left
   unfinished in that scope (empty when none); a `run/2`, a run that read others, and a scope with unfinished operations
   and no run are `EVIDENCE_INCOMPLETE`. **Decision on `run/2`:** it stays a valid, readable statement and a submission
   of it is still kept (additive, so that nothing that was kept is unreadable and nothing is reinterpreted), but with a
   declared restore it never counts at the freeze, because it says nothing of pending operations. That breaks no flow of
   the services: Reconciliation states `run/3` only, and a run that an earlier version stated is replaced by a new run
   (a new ticket), as a stale run always was. The fixtures of the tests state `run/3` by default.
4. **D5.** An escalation whose reason starts with `UNFINISHED_` is never cleared by an `escalation-review` (the review is
   kept, as a record that a person looked, and counts for nothing here). It stops standing only when a later pass
   records the operation as terminal: an `escalation-resolution` for it is kept only when the control plane holds an
   `operation/1` of that pass for that operation that is terminal (`ESCALATION_NOT_RESOLVED`, 409, otherwise). While one
   stands the incident is ineligible. Because an escalation keeps the reason of its first raising (its identifier does
   not contain it), the same block applies without the reason: an operation that the last pass left unfinished keeps the
   incident ineligible, escalated or not, reviewed or not. A pending operation also keeps its run `INCONCLUSIVE`, so the
   rule and the run agree, and either alone would stop the incident.

The evidence document keeps its type `ebenyra-recovery-evidence/1`. It gains a line `pass-inventories=<n>:<digest>` and a
line `operations=<n>:<digest>` only when a `pass/2` or an `operation/1` was kept, so the document of an incident
without them is byte for byte as before. The run lines are unchanged: the digest of a `run/3` covers its pending
operations (`ebenyra-recovery-run-digest/3`), and the `items` line covers every statement.

**Transactions.** `UnfinishedOperationResolver.Result` carries what each pass concluded for each examined operation.
`ReassertionService` states, for each pass, the `operation/1` of every examined operation first, then the steps, the
escalations and the resolutions as before, then the `pass/2`. Stating a pass again is idempotent: the statements are
deterministic and the control plane keeps the same bytes once. A pass that was interrupted is not restated; the next
pass has a new number and states the operations that are still unfinished.

**Reconciliation.** A recovery run records, from the reading that it judged each wallet by (and from the second reading
of a wallet that disagreed), the operations that Transactions lists as pending for that wallet, those that advance and
those that are blocked. It also reads them for a wallet that Transactions records and the Wallet no longer lists. A run
that read more than 100,000 states `FAILED` and none. The status of the run is unchanged.

What slice H1-C does **not** do, and does not claim: the control plane takes the class and the receipts digest of an
operation from Transactions and cannot check them against the owners (one credential states them); the 100,000 bound is
a technical value; a late `UNCERTAIN` has to be retried by Transactions, the control plane only refuses to finish with
one; the check that a pending operation of a run is the one that the last pass left is by identifier, and a run that read
an operation of another scope than its own is not detected beyond the identifier; the real control plane is shown to
judge a pending deposit that resolves and a finalization that stays escalated, but with a restore that declares nothing
restored (as `RealQuarantineEvidenceIT` does), and the drill `FullRecoveryScenarioIT` was not redesigned (done in slice H1-D);
no test killed a process in the middle of a pass (done in slice H1-D); D1 to D5 stay open for the owner.

## Slice H1-D as built

What the tests prove about the owner's criterion, and what they do not. Product code was not changed in this slice: the
tests revealed no defect. All of it is development level on synthetic data; none of it is a production claim.

**The criterion.** `FullRecoveryScenarioIT` recovers the **original** checkpoint, the one that holds the unfinished
deposit (the Ledger had journaled it, the credit had not reached the Wallet), through one incident and one restore of
Transactions, with no second incident and no later checkpoint. The reassertion resolves the pending deposit as
`CONFIRMED` (`WALLET_CREDIT` to `DONE`) while every gate is `REASSERTING`, and it does so in the very pass in which the
credits cannot be delivered, because resolving sends nothing. Intake keeps answering `503 RECOVERY_IN_PROGRESS` and the
number of operations does not change. The run of the scope with money is `DISCREPANCIES` with the two
`UNKNOWN_OPERATION` findings for the deposit that Transactions forgot, the other scope is `PASSED`, the quarantine is
kept and applied, the incident is frozen, two distinct authorities reopen it, and the routine run after it is `PASSED`.
The final reads show the ledger equal to wallet plus holds for every wallet, balances unchanged by recovery (the credit
had been applied by the Wallet before the incident), and one journal, one movement and exactly one terminal outbox
event for each deposit. The earlier second incident against a later checkpoint was deleted, not kept as a fallback. The
drill was shown to fail when the resolver is switched off (see implementation-progress).

**The matrix of the owner's mandate**, each item against the test that proves it. The tests are in `tests/financial-e2e`.

| Item | Test | Real or stand-in |
|---|---|---|
| Pending deposit | `UnfinishedResolutionIT.aPendingDepositWithALostWalletAcknowledgmentIsFinishedWhileTheKernelStaysFenced`; `RealUnfinishedOperationIT.aRestoreWithAPendingDepositResolves...`; the drill itself | Real services; the first with the stand-in control plane, the second and the drill with the real one |
| Pending withdrawal (there is no withdrawal type: a reserve with product `CASHIER_WITHDRAWAL`, then a payout confirmation, `FINALIZE_PAYOUT`) | the reserve: `aPendingReserveWhoseHoldTheWalletKeepsIsFinished...`; the payout whose capture the Wallet applied: `aPendingWithdrawalWhoseCaptureTheWalletAppliedIsFinishedAndTheMoneyLeavesOnce` (`SETTLED_PAYOUT`, one journal, one capture); the payout journaled and never captured: `aWithdrawalThatTheLedgerJournaledAndTheWalletNeverCapturedIsEscalatedAtTheCaptureAndNothingIsSent` | Real services, stand-in control plane |
| Incomplete reservation | `aPendingReserveWhoseHoldTheWalletKeepsIsFinished...` (finished, `RESERVED`); `anOwnerRestoredTogetherWithTransactionsHoldsNoReceipt...` (`MISSING_RECEIPT_UNCERTAIN`, escalated, nothing sent) | Real services |
| Interrupted settlement and cancellation | `anInterruptedFinalizationIsFinishedFromTheWalletsReceipt`; `anInterruptedCancellationIsFinishedFromTheWalletsReceiptAndTheStakeIsVoided` | Real services |
| Lost owner acknowledgment | Wallet: the pending deposit test above and the finalization and cancellation tests. Ledger: `aLostLedgerAcknowledgmentInTheCheckpointIsConfirmedFromTheJournalAndTheCreditAndTheDepositFinishesOnce` (a checkpoint taken at `LEDGER_POST`, restored after the deposit finished: confirmed from the journal and the credit, finished `CONFIRMED/FINISHED/LEDGER_POST/DONE`) | Real services |
| Partially applied operation | binding held, journal absent: `aFinalizationWhoseBindingIsConfirmedButWhoseJournalIsAbsent...` (not duplicated); journal held, capture absent: the payout test above; in the real control plane: `RealUnfinishedOperationIT.anOperationThatCannotBeResolvedKeepsTheIncidentIneligible...` | Real services |
| Competing financial decisions | `aDecisionThatTheWalletDeniedBecauseAnotherDecisionHoldsTheStakeIsACompetingDecisionAndIsEscalated`: a loss against a stake that a forgotten win decided, escalated as `COMPETING_DECISION`, no journal and no second decision, balance unchanged | Real services |
| Repeated crashes during recovery | `aTransactionsProcessKilledTwiceInTheMiddleOfAReassertionPassIsReplacedAndEveryOperationEndsOnce`: Transactions runs as its own process and is ended by SIGKILL (the helper asserts exit status 137 and that no shutdown hook ran) twice. First kill: after the Wallet answered the read of a pending deposit, held in the network, before Transactions saw it; nothing had been written. Second kill: in a new process, after it resolved and committed both operations and while it was about to keep the pass, held by a lock on `restore_pass`. A third process resumes with the next pass number and both operations end once (one `restore_operation` row, one terminal event, one journal, one movement each). Also `aReassertionThatStoppedAfterExaminingOperationsResumes...` (simulated stop) and the restart between passes in the drill (a graceful close) | Real process kill; the stand-in control plane |
| Repeated restores and reassertions | `theSameCheckpointRestoredRepeatedlyAndReassertedRepeatedlyFinishesTheDepositOnceWithNoDuplicateEffect`: one checkpoint restored three times under one incident (the deposit is pending again after each), then reasserted three times: one `restore_operation` row, one terminal event, three step receipts, one journal and one movement; `aSecondReassertionAfterTheResolutionChangesNothingAndStatesNothingNew`; the retry in the drill | Real services |
| Operation that cannot be resolved safely | the owner restored behind, the competing decision and the partial finalization above (all escalated, none sent); `RealUnfinishedOperationIT.anOperationThatCannotBeResolvedKeepsTheIncidentIneligibleEvenAfterAnOperatorReviewedItsEscalation`: the real control plane refuses the freeze before and after an operator review, refuses the reopening, intake stays `503`, the phase stays `RECONCILING`, no journal is sent | Real services and the real control plane. That test declares nothing restored |

**What is not covered, and not claimed.**

- No test combines a real restore of a database, the real control plane and an operation that stays escalated: the drill
  recovers a checkpoint whose unfinished operation is fully confirmed, and the escalated cases run either with the
  stand-in control plane (with a restore) or with the real one (declaring nothing restored).
- No kill during the `RESOLVE` transaction itself (the kill points are before it and after it; a transaction that did
  not commit leaves nothing, which the database guarantees and the `AbruptTerminationIT` tests show for the money sagas);
  no kill of the control plane or the Wallet or the Ledger during a reassertion.
- A restore of Transactions after reassertion began under the same incident is not tried (the restores are repeated while
  the incident is `FENCED`, before reassertion).
- Operation types `REVERSE` and legacy, quarantined and recovery-blocked operations are covered by the classifier unit
  tests (`UnfinishedClassifierTest`, `UnfinishedOperationResolverTest`), not end to end. A payout whose binding
  acknowledgment is lost has no test of its own; the finalization test of the same step stands for it.
- After an operator reviewed an escalation, the reopening can only be shown refused: the incident is never frozen, so no
  evidence exists for the authorities to sign.
- D1 to D5 stay open for the owner. The class of an operation is stated by Transactions alone, and the control plane
  cannot check it against the owners.
- Timing, load and any production deployment are not measured.

## Owner decisions of 2026-12-10

The owner approved the conservative defaults. They are decisions now, for development; none is a G3 approval.

| Id | Decision |
|---|---|
| D1 | **Approved.** The conservative escalation policy stays. Recovery does not execute undispatched financial steps. |
| D2 | **Approved.** The existing narrow definitive-refusal rules stay. |
| D3 | **Approved for development.** A finished operation appends its normal terminal outbox event. **Before the first real publisher or consumer exists, three things are mandatory:** a deterministic event identity, uniqueness on the natural key `(aggregate_id, event_type, aggregate_version)`, and deduplication by an inbox in every consumer. Tracked as release blocker RB-7. |
| D4 | **Approved.** Recovery never unblocks a recovery-blocked operation. |
| D5 | **Approved.** An unresolved unfinished-operation escalation prevents reopening. |

The evidence defaults and hard ceilings of ADR-020 (20 runs per scope, 64 MiB, 200,000 findings; ceilings 100, 256 MiB and
1,000,000) and the bound of 100,000 operations in the inventory of a scope and in a run statement are **provisional development
limits**. Production values need capacity testing (RB-8).

## Approval

Accepted for development implementation by the owner mandate of 2026-12-08. G3 approval is pending. D1 to D5 were decided by the owner
on 2026-12-10 (above).

## Path note (2026-12-14, spec 008)

Of the `libs/platform` references above, `Outbox.java` is now in `infrastructure/outbox/java`
(`com.ebenyra.infrastructure.outbox`), and `AdmissionMode` is now in `common/java/common-application`
(`com.ebenyra.common.application.ports`). The decisions are unchanged.
