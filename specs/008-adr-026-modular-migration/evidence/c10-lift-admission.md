# C10 (T10.1, T10.2): quarantine lift admission

Base: `44ce7e5` plus the uncommitted amendment. No database change of any kind: the 57 migration files and every SQL
statement are unchanged, and the admission value that is written to `ebenyra.admission` is byte for byte the same.

## 1. The defect

`QuarantineLiftServiceImpl.lift` read the incident and epoch of the lease (`RecoveryIncidents.require`,
`gate.currentEpoch()`), verified the two authorities against them and then opened the transaction that admitted and wrote.
Between the reads and the admission the recovery context could change (the lease lost, a later incident replacing the
epoch). The database admission only proves that the lease and the gate row agree with each other at admission, not
that they equal the epoch the signed lift names. The lift was stored with the epoch read before and not the one admitted.
The reproduction (T10.1) placed a recovery transition between the read of the epoch and the admission with a delegating
gate.

## 2. The correction

| Interface | Change |
|---|---|
| `AdmissionGate.admit(AdmissionMode)` | now returns `AdmittedContext` (was `void`) |
| `AdmittedContext(long epoch, String incident, String phase)` | new record in `common-application` ports |
| `UnitOfWork.admittedWith(AdmissionMode, Function<AdmittedContext,T>)` | new, abstract; admission is the first action of the writing transaction and the work receives the context |
| `UnitOfWork.admitted`, `admittedCall`, `admittedRun`, `required`, `call`, `run`, `readOnly`, `snapshot` | unchanged (source compatible) |
| `JdbcAdmissionGate` | builds the context from the same lease and gate row as the check (no second read); writes the same GUC value as before |
| `SpringUnitOfWork` | implements `admittedWith` (`writing.execute(status -> work.apply(gate.admit(mode)))`) |
| `RecoveryIncidents.require(AdmittedContext, UUID)` | new overload, the same `INCIDENT_MISMATCH` refusal against the admitted context |

Every implementer and fake of the two shared interfaces was updated (the seven test fakes of `UnitOfWork` and the
production `SpringUnitOfWork` and `JdbcAdmissionGate`; the `AdmissionGate` mocks are unchanged).

`QuarantineLiftServiceImpl.lift`:

1. The pre-reads (`RecoveryIncidents.require`, `gate.currentEpoch()`, the read of `recordedAt`, verification, the
   `LIFT_MISMATCH` comparison) stay in their order as ADVISORY fast-fail. They prove nothing.
2. A replay (the lift is already recorded) is answered in a read-only transaction: `quarantines.find`, `requireSame`,
   `lifts.find`; the same digest answers `recorded=false`, another digest is `LIFT_CONFLICT`. No admission and no write,
   as before (it was a writing transaction without admission and wrote nothing).
3. A new lift is written in `transaction.admittedWith(LIFT, context -> write(...))`. The first act inside is to require
   that `context.incident` equals the incident of the call (`INCIDENT_MISMATCH`) and of the signed request, and that
   `context.epoch` equals the signed epoch (`LIFT_MISMATCH`). A difference throws, the transaction rolls back and nothing
   is written. Then `quarantines.find`, `requireSame`, `lifts.find` (a concurrent winner answers `recorded=false` or
   `LIFT_CONFLICT`), `requireResolvedBy`, `lifts.add`. The stored epoch is the signed one, equal to the admitted one.
4. The statement to the control plane stays after the commit and outside any transaction
   (`HttpRecoveryEvidence` keeps its `isActualTransactionActive` guard, unchanged).

Unchanged: two-authority verification, scope, intent, basis-run and quarantine checks, the append-only record,
idempotency, re-submission after an interrupted statement, no monetary side effect.

## 3. Precedence changes

| Case | Previous | Corrected |
|---|---|---|
| New lift, the lease or epoch changed after the pre-reads | recorded under the epoch read before, or refused by the database only if lease and gate disagreed | refused inside the admitted transaction (`LIFT_MISMATCH`, `INCIDENT_MISMATCH`, or the admission's own `RECOVERY_*` refusal); nothing is written |
| New lift, no such quarantine (`QUARANTINE_NOT_APPLIED`) | refused before admission (admission was after these checks) | refused after admission, inside the transaction |
| New lift, quarantine differs from the request (`requireSame`, `LIFT_MISMATCH`) | before admission | after admission |
| New lift, the operation does not resolve the quarantine (`requireResolvedBy`, `LIFT_REFUSED`) | before admission | after admission |
| New lift while the service is fenced | `QUARANTINE_NOT_APPLIED` or `LIFT_MISMATCH` or `LIFT_REFUSED` first if those applied, else the fence refusal | the fence refusal first (nothing is read) |
| Replay of a recorded lift | a writing transaction without admission, then answers | a read-only transaction, then answers; same answers and codes |
| Ordinary refusals before the transaction (`LIFT_MISMATCH` of epoch, finding, scope; `INCIDENT_MISMATCH`; verification failures) | unchanged | unchanged (advisory pre-reads keep their order) |

Update to an existing test: `QuarantineLiftServiceTest` keeps every previous expectation; its fake `UnitOfWork` now
fails if `required` is used, records `admittedWith`, and grants a context equal to the signed request by default.

## 4. Gate

`ArchitectureRules.fencedServicesWriteOnlyAdmitted` refuses every method of `UnitOfWork` that is not in the allow list
`admitted`, `admittedWith`, `admittedCall`, `admittedRun` (admitted writes) and `readOnly`, `snapshot` (read-only,
write nothing): that refuses `required`, `run` and `call`, direct and by method reference, and any entry point added to
the interface later. No exception for any service; the lift service was the only fenced code that used `call`. The
fenced set is still asserted (`ledger`, `reconciliation`, `transactions`, `wallet`), so the rule is not vacuous.
`recovery-control` does not import the fence, is not selected and is unaffected (it keeps using `call`/`run`).
Fixtures: violations `RequiringHandler`, `RunningHandler` (existing) and `CallingHandler`, `CallReferencingHandler`
(new, `call` direct and by reference); compliant `AdmittedContextHandler` (every admitted entry point and `snapshot`).

Hardened afterwards (`c10-hardening.md`): the allow list is matched by full signature (name and parameter types), so a new
overload of an allowed name is refused too, and `AdmittedContext` is in the inventory of admission types.

## 5. Tests

- `QuarantineLiftServiceTest` (unit): admission is the first action and the evidence is stated after it; epoch change and
  incident change refuse with nothing read or written; a refused admission records and states nothing; a recorded lift
  and a conflicting one are answered without admission; a concurrent winner is answered without a second record;
  refusals of the quarantine and the resolution now follow the admission.
- `JdbcAdmissionGateTest`: the returned context equals the lease used and the GUC value; a refusal returns no context.
- `QuarantineLiftAdmissionRaceIT` and `QuarantineLiftAdmissionIT` (real PostgreSQL, control plane and services; replace the reproduction; two sandboxes because replacing the epoch ends the authorization): lease lost, a
  later incident replacing the epoch, the later refusal, then a valid lift under the correct context requested
  concurrently with the first statement to the control plane interrupted, retried and repeated; the stored incident and epoch
  equal the admitted context; no evidence call inside a transaction; balance, ledger position, wallet status, holds,
  operations and reservations unchanged.
  After the review (`c10-hardening.md`) the race test waits, with a bounded poll and no sleep, until the lease is at the
  later epoch in `RECONCILING` and the gate row agrees, then asserts unconditionally that an admitted context exists, that
  it differs from the signed request, that the refusal is `INCIDENT_MISMATCH` or `LIFT_MISMATCH` from the comparison inside
  the transaction, and that no lift row and no evidence call exist; the positive test asserts that the repeated calls took
  no admission.
- `ModularRuleDetectionTest`: the new violating and compliant fixtures.

## 6. Deferred, outside the lift scope (reported, not fixed)

- `QuarantineServiceImpl` and `ReassertionServiceImpl` read `gate.currentEpoch()` before admission and store that epoch
  in the quarantine and reassertion records. Same class of defect: the stored epoch is not the admitted one. They should
  move to `admittedWith` and compare the admitted context.
- `LIFT_NOT_STATED` is retryable even when the control plane refuses the statement with a 4xx (a refusal that a retry
  cannot cure); the receipt does not distinguish an outage from a refusal.
