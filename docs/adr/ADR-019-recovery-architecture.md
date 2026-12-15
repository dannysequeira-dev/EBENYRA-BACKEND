# ADR-019 — Financial recovery after independent database restore

- Status: accepted for implementation (owner decision of 2026-11-30, "option 2"). **Implementation in
  progress**: the table in [Implementation status](#implementation-status) governs what exists.
- Date: 2026-11-30
- Owner: Danny Sequeira
- Affects: S24, S25, S28, S29, deployment configuration, backup and restore procedure

## Context

Each service owns a private database, so any one of them can be restored to an earlier point than the
others. Two failures follow from the previous design:

- **FH-1, reproduced.** Only Transactions recorded idempotency keys, and it generated random
  operation identifiers. After a restore of Transactions alone, a retried key became a new operation,
  the owners did not recognise it, money moved twice and reconciliation passed.
- **FH-2, from code reading.** Nothing compares reservations with holds. A restore of the Wallet alone
  can lose a hold, after which the stake is spendable and reconciliation passes.

The same cause also allows a second, competing decision after a lost one, silently lifts a wallet
freeze that a Wallet restore forgot, and leaves effects that no operation explains.

## Options

1. Distributed transactions, a shared idempotency store or cross-service SQL: rejected, they break
   database ownership.
2. Deterministic identifiers only: rejected. They do not stop a competing decision under another key,
   detect effects that nobody retries, or protect against an owner restore.
3. Payload hash inside the identifier: rejected. A conflicting retry would be a new operation.
4. A read-only hold check before settlement: rejected, it has a race and does not stop a release.
5. Automatic rollback detection by comparing sequence numbers: rejected, concurrent commands arrive
   out of order.
6. Layered mechanisms in each owner, a fail-closed recovery fence held outside the databases, and
   complete reconciliation: **chosen**.

## Decision

| # | Mechanism |
|---|---|
| M1 | **Derived identities.** Operation from tenant, book, caller, type and idempotency key, never the payload. Reservation, which is also the hold, from the reserve operation. Journal from tenant, book and operation, derived by the Ledger. Wallet from tenant, book, player and currency. `platform.core.DerivedId` is a version 8 UUID over the canonical request encoding; the purpose string carries its version |
| M2 | **Owner intent fingerprint.** Wallet and Ledger store, in the transaction of the effect, a fingerprint of the original intent per operation, and refuse another one with `409 OPERATION_CONFLICT` |
| M3 | **One decision per hold in the Wallet.** A saga step binds the hold to its deciding operation before the Ledger is called |
| M4 | **One settlement journal per reservation in the Ledger**, enforced by a unique index |
| M5 | **Recovery fence.** An epoch floor and Ed25519 verification keys in deployment configuration, outside every database. A service whose database is behind the floor is fenced: it refuses new financial operations. Leaving the fence needs a statement signed by two distinct keys held offline, bound to the epoch and to the digest of reconciliation evidence. Every effect command carries the epoch |
| M6 | **Roll forward, never edit.** Recorded steps are sent again to a restored owner through the normal idempotent commands. Lost work found by reconciliation is quarantined: only its original intent may complete it |
| M7 | **Complete reconciliation.** Reservations against holds, owner operation identities and fingerprints against Transactions, recorded steps against effects, one settlement, freeze regression, blocked work and epoch agreement. It cannot pass with missing or contradictory evidence |
| M8 | **Coordinated backup and restore** with a manifest, verification, a drill and a runbook |

## Trust boundaries

- A restored database is not trusted to say that it was not restored. The epoch floor and the public
  keys come from deployment configuration; the private keys are held outside the system by two people.
- A service runtime role cannot forge admission: the stored statement is verified against the
  configured keys.
- The owners keep trusting the holder of the Transactions credential, as in ADR-002.

## Guarantees and limits

Derived identities protect only records created after this change; earlier rows keep their random
identifiers. The cut-over is therefore recovery epoch 1.

**Not detected automatically:** a restore of a dump taken within the current epoch (point-in-time
recovery or an ad-hoc dump) that nobody declares; a restore of every database together with a
rollback of configuration; loss of reconciliation evidence. Such a restore is found only by a
reconciliation run, and no scheduler exists. Nothing here is a recovery point or recovery time claim.

## Implementation status

| Mechanism | State | Evidence |
|---|---|---|
| M1 derived identities | Implemented | `OperationIdentityTest`, `TransactionsRestoreIT` (the FH-1 reproduction no longer moves money) |
| M2 owner intent fingerprint | Implemented in the Ledger and the Wallet | `JournalCommandServiceTest`, `WalletRecoveryGuardIT`; both databases require it for new effects |
| M3 one decision per hold, taken before the journal | Implemented (`WALLET_BIND`) | `TransactionsRestoreIT` (a forgotten journaled win cannot be released, a forgotten cancellation cannot be followed by a journaled win), `WalletRecoveryGuardIT`, `RecoveryIT`, `AbruptTerminationIT` |
| M4 one settlement per reservation | Implemented | `TransactionsRestoreIT`: a loss after a forgotten win posts no journal |
| M7 complete reconciliation | **Implemented as recovery runs.** Reservations against holds, hold ownership and decision operation, owner operation identities and intent fingerprints against Transactions, recorded steps against owner effects, settlement journals, blocked and in-flight work (counted apart), freeze regression with re-freeze through `FREEZE`, and a digest-bound evidence statement for the control plane. A recovery run cannot pass with a finding, unfinished work, an unreadable source or without its digest (database check). A run covers every wallet that Transactions records, the Wallet lists or the Ledger has an account for; it states at most 5,000 findings and is `FAILED` beyond that. Not yet: agreement of the gates that the sources report, the control head and the checkpoint digest in the digest of a run, and paging of the new reads | `RecoveryEvaluatorTest`, `RecoveryRunEvidenceTest`, `RecoveryRunServiceTest`, `RecoveryEvidenceIT`, `HoldCheckTest`, `ReconciliationIT`, `WalletRestoreIT` |
| M5 | **Partial.** The external control plane of [ADR-020](ADR-020-recovery-control-plane.md) exists with its trust registry, checkpoint registration, incidents, signed lease, two-of-two approvals, revocation and reopening of its own state. Wallet, Ledger, Transactions and Reconciliation hold a gate, verify the lease and the opening with `ReopeningVerifier`, and refuse every change of a financial table that is not admitted ([ADR-020](ADR-020-recovery-control-plane.md#the-fence-in-the-four-services)). A service whose watermark is below the floor that the control plane signed for it in the same epoch is fenced: the control plane refuses its lease (`409 RECOVERY_WATERMARK_REGRESSION`), keeps the regression for that service and epoch, enters `WATERMARK_REGRESSION` in its control log (the first report, then at most one entry per 15 minutes), counts it (`ebenyra_recovery_watermark_regression_total`, `..._active`) and the alert `RecoveryWatermarkRegression` fires; the service removes its lease and accepts none of that epoch or an earlier one afterwards. No incident starts by itself. Three cases are told apart: a gate of an older epoch (refused by admission, not a regression), the same epoch below the floor (detected), and the same epoch restored within the last lease interval before the dump (**not detectable**). A restore of the control plane database, and a rollback of the whole stack, are **not detected** and need the trust anchor of [ADR-023](ADR-023-watermark-trust-anchor.md), which is proposed and not built. Coordinated backup is implemented as scripts (see the runbook). Review fixes of 2026-12-03: the database admits `REASSERT` only when the lease itself is in the reassertion phase (the transaction states `<epoch>:<mode>:<lease phase>`), `RECORD` cannot insert an operation or a reservation and `FREEZE` cannot insert a wallet, and Transactions sends effects only while its lease permits that kind of work | `TrustDocumentTest`, `TrustRegistryIT`, `ControlDatabaseIT`, `CheckpointRegistrationIT`, `IncidentLifecycleIT`, `LeaseIT`, `WatermarkRegressionIT` (control plane and end to end with the real control plane), `FenceMonitorTest`, `HttpFenceLeaseClientTest`, `ApprovalPolicyTest`, `ReopenIT` |
| M6 roll forward, never edit | **Implemented for reassertion, quarantine, escalation and the legacy policy.** Transactions sends its recorded steps again (Ledger first, then Wallet) through the idempotent owner commands in the `REASSERT` mode, repeats until a pass applies nothing new, keeps every outcome (`restore_step`, `restore_pass`) so that an interrupted run resumes, and states it as evidence. A denial of a reasserted effect is never recorded by the Wallet (`REASSERT_DEFERRED`). Whatever an owner refuses, and every record older than derived identities (`identity_version` NULL), becomes an escalation and is never sent or rewritten. A quarantine (`recovery_quarantine`, append only) lets only the recorded intent complete an operation or reservation: another intent under the key is `IDEMPOTENCY_CONFLICT`, another decision is `RESERVATION_UNDER_RECOVERY`. A quarantine must equal the proposal that a reconciliation run derived for its finding and is applied only after the control plane kept it; a lost effect of a succeeded operation, a duplicate settlement and a money mismatch have no proposal. A governed, append-only lift of a quarantine exists at development level ([ADR-021](ADR-021-governed-quarantine-lift.md)); it changes the reported status and never the guard, and its limits are in that ADR and the runbook. Nothing is created, released, reversed or compensated automatically. The report of a pass cannot tell an effect that was newly applied from one that the owner already held: both count as applied the first time | `WalletRestoreIT`, `LedgerRestoreIT`, `MismatchedCheckpointsIT`, `InterruptedRecoveryIT`, `LegacyRecoveryIT`, `MixedVersionRecoveryIT`, `RecoveryFenceIT` |
| M8 coordinated backup and restore | **Implemented as sandbox scripts and a runbook.** `scripts/dr/` dumps in the fixed order, reads the facts from scratch copies, writes the `ebenyra-backup/3` manifest (`ebenyra-backup/2` stays readable), registers it with the control plane, verifies it with another credential that restores and recomputes, and restores selected databases only for the registered and declared checkpoint; the drill runs in the image gate. The runbook ([disaster-recovery](../operations/disaster-recovery.md)) states the guarantees and limits. No scheduler, no off-site storage, no point-in-time recovery, no production signing | `scripts/dr/dr-drill.sh` through `scripts/check-images.sh` |

## Consequences and risks

- More owner state and one more Wallet call per settlement once M3 lands.
- Operators must declare restores and keep two signing keys.
- Lost intents that no client retries have no adoption workflow.

## Rollback and upgrade

Identifiers are stored, never derived again. **The code cannot be rolled back across these
migrations:** an earlier Ledger cannot write a journal without a fingerprint, an earlier Wallet cannot
write an effect without a claim, and an earlier Transactions cannot start or read the new steps.
Correct a fault with a forward change.

Upgrade without mixing versions: stop new intents, wait until no operation is pending, stop every
service, upgrade the Ledger and the Wallet, then Transactions and Reconciliation, and only then accept
intents again. A mixed deployment blocks operations (a missing route or a missing fingerprint), and
each then needs a governed resume.

## A refused decision

A finalization or cancellation first asks the Wallet for the decision of the hold. A refusal is
recorded, the operation ends `REJECTED` with `HOLD_DECIDED`, having done nothing, and the reservation
returns to `RESERVED`. This lets the original decision that Transactions forgot be sent again and
complete.

## Open review findings

From the implementation review of 2026-12-01.

**Closed on 2026-12-01:** weak (small-order) Ed25519 keys. `platform.core.SignedStatements` accepts a
key, for verification and for its digest, only as an exact Ed25519 SubjectPublicKeyInfo in canonical
Base64 whose coordinate is canonical and not that of a small-order point. `SignedStatementTest`
refuses the 14 published small-order encodings, canonical and not, other algorithms and other
encodings. The check does no curve arithmetic: a key with only a small-order component is not
detected. This closure has not had an independent review.

**Open, none yet fixed:** the Wallet's decision insert does not re-read the winner; operation and reservation inserts rely on earlier arbitration under their
derived keys; obligations carry no currency; reversal holds are not checked for state or amount;
reconciliation reads are unpaged; the binding publishes no fact; a blocked operation's freeze also
needs a governed unfreeze; derived identities change if a caller is renamed.

## Refused decisions leave Transactions out of step

A decision that Transactions forgot in a restore still decides the Wallet hold. Every later decision
is refused, ends `REJECTED` and returns the reservation to `RESERVED` and publishes `Rejected`, while
the Wallet and the Ledger show the original decision. No money moves twice, but the reservation is
excluded from expiry for good, each new decision adds a rejected row without a limit, and only a
reconciliation run (a `RESERVED` reservation whose hold is decided) shows it. A recovery runbook
entry and a cap on rejected decisions per reservation are not built. A reservation returns to
`RESERVED` only with a rejection of the kind that it waited for (database migration `V5`).

## Amendment of 2026-12-01: where the recovery state is held

[ADR-020](ADR-020-recovery-control-plane.md) changes M5. The authoritative epoch, checkpoint and
incident state is held by an external recovery control plane with its own database cluster, not only
by deployment configuration. The configured floor, keys held outside the system, two distinct
approvals and verification by each service remain. Nothing above this heading is changed except the
status table and the review findings, which record progress.

## Approval

Owner instruction of 2026-11-30 approving option 2 and authorizing the required decisions, safeguards,
persistence changes and internal contracts. G3 financial sign-off is pending; this record is not a
financial approval.

## Path note (2026-12-14, spec 008)

`platform.core.DerivedId` named above is now `com.ebenyra.common.domain.identity.DerivedId`
(`common/java/common-domain`), and `platform.core.SignedStatements` is now
`com.ebenyra.common.recoverytrust.SignedStatements` (`common/java/common-recovery-trust`). The decisions are unchanged.
