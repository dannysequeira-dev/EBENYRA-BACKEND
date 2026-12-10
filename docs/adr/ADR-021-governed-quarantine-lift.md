# ADR-021 — Governed quarantine lift

- Status: **approved by the owner on 2026-12-09 with the restrictions below; implemented at development level.** It is
  not production ready: see "What is not built" and "Open decisions".
- Date: 2026-12-07 (proposed), 2026-12-09 (approved and implemented)
- Owner: Danny Sequeira
- Affects: S24 Transactions, S28 recovery control plane, ADR-019 M6, ADR-020, ADR-024

## Context

A quarantine (`recovery_quarantine`, append only, in Transactions) lets only the recorded intent complete an operation
or a reservation. ADR-019 M6 and the runbook said "no governed lift exists", rated Medium for a draft pull request and
a release blocker before real funds. The ADRs settle that a recovery never creates, releases, reverses or compensates
an obligation and that two-of-two signed approvals exist. They did not settle when a quarantine may end.

## Decision

The owner approved a lift under these restrictions, which are authoritative and are implemented as stated:

1. **A lift is an append-only record, never a deletion.** `quarantine_lift` in Transactions refers to the quarantine by
   finding id. The quarantine row is never changed. The lift changes the *reported* status of the quarantine
   (`ACTIVE` to `LIFTED`) and the release-gate accounting only.
2. **The guard does not change.** `Quarantine.requireAllows` reads the quarantine and not the lift, so a lift can never
   let a competing decision through (the architect's finding: relaxing the guard after a lift would authorize one).
   A lift moves no balance, creates no operation, releases no hold, settles no reservation and unfreezes no wallet. The
   protections of terminal decisions and settlements stay.
3. **Two distinct authorities, verified twice.** One technical and one financial approval, distinct principals,
   subjects and key digests, with expiry and nonce replay refusal, verified by the control plane
   (`ApprovalPolicy`, which also checks revocation) and independently by Transactions (`LiftVerifier`, against the roots,
   the minimum trust version and the state key of its own configuration). **Transactions cannot check revocation**: a
   revocation made after authorization is stopped only by the control plane and by raising the minimum trust version.
4. **The approvals bind the complete lift.** Statement `ebenyra-recovery-lift-approval/1` carries every field of the
   request (environment, deployment, action `LIFT`, incident, epoch, quarantine incident and epoch, finding, scope,
   category, quarantine subject, expected operation, intent hash, proposal digest, applied-statement digest,
   disposition, basis run id, sequence, digest and checkpoint, control head), the digest of the request, the signer
   (role, principal, subject, key id and version), the trust version, a nonce and the issue and expiry times. The
   control plane builds the request from the evidence that it kept, so people sign what was verified.
5. **A later complete recovery run shows the original finding resolved.** The basis is the newest counting run of the
   scope of the quarantine in the current incident and epoch, with a ticket and nothing outstanding, at the declared
   checkpoint, that read the pending operations (`run/3`), that was kept after the quarantine was applied, and whose
   status is `PASSED`. Finding identifiers change from run to run, so `PASSED` is the only verifiable "resolved".
   **Consequence:** any unrelated finding in that scope keeps a lift from being requested until a run passes.
6. **One disposition only: `ORIGINAL_INTENT_RESOLVED`**, with a basis that is checked in the control plane against kept evidence. The database of Transactions proves again only
   what it holds itself: that the operation completed with the recorded intent in the scope; it does not see the basis run. There is no void
   and no compensation disposition. A `LEGACY` quarantine, whose intent cannot be verified, is never lifted.
7. **Only in `RECONCILING` of an active incident**, which may be a later incident than the one that made the
   quarantine. There is no endpoint for normal operation. The admission mode `LIFT` is admitted by the application
   (`FenceLease.permits`) and by the database only in the lease phase `RECONCILING` while the gate row is not `OPEN`,
   and no table that holds money lists it.
8. **Durable evidence of the application, and safe recovery from interruptions** (see "Flow").

## Flow

Control plane (`/v1/recovery-control/incidents/{id}/lifts/{findingId}`):

1. `POST` (operator, `recovery-control:operate`) builds the request from the evidence and returns it with its digest.
   Identical requests return the first record; a request whose basis moved is appended as a new one.
2. `GET .../binding` (read) shows the request and whether the evidence still gives exactly it.
3. `POST .../approvals` (approval submitter) takes one signed approval. Concurrent approvals serialize on the control
   head. A second counting approval of the same role is refused (`APPROVAL_ALREADY_PENDING`).
4. `POST .../authorize` (operator) decides that two valid approvals exist, signs
   `ebenyra-recovery-lift-authorization/1` with the state key and returns what Transactions verifies. One
   authorization per finding, ever: another lift of the same quarantine is `LIFT_CONFLICT`.

Transactions (`POST /v1/money/restore/incidents/{incidentId}/quarantines/{findingId}/lift`, permission
`money:restore:lift`, which no shipped credential holds): verifies the proof for itself, compares the request with its
own quarantine field by field, with the lease (incident, epoch) and with the scope of the caller, checks in the
application that the expected operation succeeded by the recorded intent (and, for a reservation, that it is the
decision about it and the reservation is terminal), and inserts the record under `LIFT`. A `BEFORE INSERT` trigger with
the rights of the caller (no `SECURITY DEFINER`) proves again in the database what Transactions holds (the operation, its intent, its scope and, for a reservation, its terminal state), not the basis run. It then states
`ebenyra-recovery-lift-applied/1` to the control plane, which keeps `LIFT_APPLIED` in its log.

Interruptions: the control plane refuses to freeze an incident (and to authorize its reopening) while a lift that it
authorized is not stated as applied (`LIFT_NOT_APPLIED`, from summary columns, never by parsing bodies). Calling the
lift again repairs every interruption: a lift that is already recorded is not recorded twice and is judged at the time
it was recorded, so approvals that expired meanwhile do not block the repair. The evidence document gains a
`lifts=<count>:<digest>` line only when lifts exist, so the document of every other incident is byte for byte as before.

## Deviations from the design that the architect proposed

- The control plane keeps lifts in their own tables (`lift_request`, `lift_approval`, `lift_authorization`, migration
  V15) and not as evidence items, because the evidence table parses statements in SQL by kind and a new kind would
  have changed that function. The requirement is met the same way: summary columns, no body parsing.
- The Transactions endpoint is `/v1/money/restore/incidents/{id}/quarantines/{findingId}/lift`, in the style of the
  existing `/v1/money/restore/...`, not `/v1/recovery/...`.
- A `RESERVATION` quarantine is lifted only when the reservation is `SETTLED_WIN`, `SETTLED_LOSS`, `SETTLED_PAYOUT` or
  `VOIDED`. `REVERSED` and the pending states are refused (conservative; revisit with the owner).
- The statement of the application is routed through the existing evidence endpoint of the control plane, by its type.

## What is not built, and open decisions

- **Carry-forward gap.** A quarantine, or a lift, that a *later restore* of the Transactions database does not bring
  back is lost with that restore. The control plane keeps the evidence of every incident and can show that a
  quarantine existed, but nothing re-applies a lost quarantine or lift. Known limit, documented in the runbook. A lift
  of a quarantine of an earlier incident works only while that quarantine is present in the database of Transactions.
- **One finding, one lift.** Several findings can quarantine the same operation (the Wallet and the Ledger each state
  it). Each is lifted separately; the guard stays while any quarantine of the subject stands.
- No custody and no signing tool for the authorities (as for reopening); the sandbox bootstrap signs with file keys.
- Revocation after authorization is not seen by Transactions (as for a reopening); raising the minimum trust version
  is the fence.
- No metric or alert on a lift yet beyond the control log entries (`LIFT_REQUESTED`, `LIFT_APPROVAL_SUBMITTED`,
  `LIFT_AUTHORIZED`, `LIFT_APPLIED`, and the refusals) and the `quarantine_lift` table.
- `REVERSED` reservations and the dispositions the owner may want later (for example an operation voided by a
  procedure) are not handled and need a new decision. Nothing here compensates or voids anything.
- Known low limits from the independent review: the lift service reads the operation and reservation inside a transaction that
  the admission then joins, so the gate row is not the first statement of that transaction (the trigger proves the same again, so
  safety does not rest on it); and the status read `GET /v1/money/restore/quarantines/{findingId}` is not scoped by tenant and book,
  because the quarantine row carries no scope (it needs `money:recovery:read` and an unguessable finding id). **Closed on 2026-12-10 (see the owner decisions below).**
- No production claim: this is the development level of a sandbox.

## Required tests (all present; see docs/delivery/implementation-progress.md for the results)

Same principal, subject and key refused; binding mismatch per field; nonce replay; expiry; stale basis (run no longer
newest, superseded, outstanding ticket, not passed, another checkpoint or epoch); lift of an unapplied quarantine; an
expected operation `REJECTED` or `PENDING` at the application and at the database trigger; lift while the gate is
open; mode `LIFT` on tables that hold money; balances, holds, reservations and freezes unchanged and the guard
identical after a lift; interruption between authorization, application and the statement of it, and retry;
concurrent double lift; control plane outage during the lift; unauthorized callers; the real control plane end to end;
the append-only triggers.

## Consequences and rollback

The change is additive: two migrations (`V13` in Transactions, `V15` in the control plane), a mode and two
verifiers. Rollback is to stop granting `money:restore:lift` and the operator permission; existing records stay.

## Owner decisions of 2026-12-10

- A lift of a `REVERSED` reservation stays **refused**.
- The original-intent guard stays after a lift: the lift never changes `requireAllows`.
- **Carry-forward of quarantines and lifts across a later restore is mandatory before production** and is a release blocker
  (RB-1). It must not replay stale authorizations blindly: an authorization is bound to its incident, epoch, evidence and trust
  version and is judged again, never re-applied as it was.
- Production key custody and signing stay pending (RB-2).
- The status read `GET /v1/money/restore/quarantines/{findingId}?tenantId=&bookId=` now establishes scope from authoritative
  data: the recorded lift, otherwise the scope of the expected operation. Another tenant or book, and an unknown finding, are
  answered alike (404, the status code: the time of the answer is not equalized, and a finding id has to be guessed first). When no scope can be established (the expected operation is not in this database) nobody reads the status through
  the API: the platform refuses a credential that covers every scope and holds the read permission, so no such principal exists,
  and an identifier is never an authorization. The control plane and the database hold the record in that case. The earlier limit of an unscoped read is closed.

## Approval

Approved by the owner on 2026-12-09 with the restrictions above. Approval covers the development level described
here, not production use.
