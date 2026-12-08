# ADR-021 — Governed quarantine lift

- Status: **proposed, not approved. Nothing in this ADR is implemented.** It needs the owner's decision on the open
  questions below before any code is written.
- Date: 2026-12-07
- Owner: Danny Sequeira
- Affects: S24 Transactions, S28 recovery control plane, ADR-019 M6, ADR-020

## Context

A quarantine (`recovery_quarantine`, append only, in Transactions) lets only the recorded intent complete an operation
or a reservation. It is never removed: ADR-019 M6 and the runbook say "no governed lift exists", rated Medium for a
draft pull request and a release blocker before real funds. The ADRs settle that a recovery never creates, releases,
reverses or compensates an obligation and that two-of-two signed approvals exist. They do **not** settle when a
quarantine may end. Lifting a `RESERVATION` quarantine permits another decision about a stake, which is a money
effect. The constitution forbids inventing house rules, so the semantics below are a proposal.

## Proposal

1. **A lift is a record, never a delete.** A new append-only table `quarantine_lift` in Transactions refers to the
   quarantine by finding id. `Quarantine.requireAllows` stops restricting a subject only when a lift record exists.
   The lift moves no balance, creates no operation, releases no hold and unfreezes no wallet. A frozen wallet stays
   frozen until its own governed release.
2. **A signed statement `ebenyra-recovery-lift/1`** binds: environment, deployment, incident, epoch, tenant, book,
   finding id, quarantine proposal digest, category, subject, requested action (`LIFT`), disposition, basis, trust
   version, nonce, issue and expiry times. Any mismatch is refused.
3. **Two people.** One technical and one financial approval through the existing `ApprovalPolicy`: distinct
   principals, subjects and key digests. Both the control plane and Transactions verify them against their own roots.
4. **Idempotent and replay safe.** The nonce is unique; a repeated identical request returns the first record; a second
   lift of the same quarantine with another statement is a conflict; concurrent approvals serialize on the control head.
5. **Stale evidence.** The basis is the digest of a later recovery run of the same scope that examined every wallet and
   no longer finds the finding. A lift of a quarantine that Transactions never applied is refused.
6. **Admission.** The database gate gets a mode `LIFT`, admitted only in a phase the owner names.
7. **Observability.** Metric, audit log entry in the control plane, alert on a lift.

## Decisions the owner must make

- Which dispositions exist (for example `INTENT_COMPLETED`, `OPERATION_VOIDED_BY_PROCEDURE`) and what each permits.
  The ADRs do not define any.
- In which phase a lift may happen (during an incident only, or also in normal operation under a new incident type).
- Whether lifting a `RESERVATION` quarantine may allow a different decision, or only ends the restriction for the
  recorded decision.
- Whether the lift needs a basis run, as proposed, or a manual finding review.

## Required tests when approved

Same principal for both approvals refused; binding mismatch per field; nonce replay; expiry; stale basis; lift of an
unapplied quarantine; balances and wallet freezes unchanged after a lift (property test); concurrent double lift;
unauthorized caller; control-plane outage during the lift; the append-only trigger of the new table.

## Consequences and rollback

Nothing changes until approved. If approved, the change is additive (new table, new mode); rollback is to stop
accepting `LIFT` statements, leaving existing records in place.

## Approval

Pending. Not approved by existence.
