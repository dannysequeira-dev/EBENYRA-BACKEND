# Spec 009 (proposed scope): Recovery Admission Hardening

Status: original proposed scope retained. After PR #9 (spec 008) was merged, the owner directed the epoch-binding
patches and reported the first two sets of tests passing locally. The remaining candidate scope is not approved
as a whole, and this checkpoint is not a completed spec, plan, tasks or final acceptance. The constitution's
approval and final evidence requirements still apply.

## Why

The independent reviews of the modular migration found that the quarantine lift stored an epoch read before the write was
admitted. The lift was corrected in spec 008 (`4172b91`). The same class of defect remains elsewhere and the owner does not
accept it as a permanent limitation
([release blockers](../../docs/delivery/release-blockers.md)). The epoch-binding items below must be addressed before new
functional service development begins.

## Candidate scope

1. **Epoch binding in `QuarantineServiceImpl`.** It reads the incident and `gate.currentEpoch()` before admission and stores
   that epoch in the quarantine. Bind the stored incident and epoch to the context that `admittedWith` returns, comparing
   inside the admitted transaction, as the lift does.
2. **Epoch binding in `ReassertionServiceImpl`.** A run reads `gate.currentEpoch()` once at its start and records steps,
   passes and escalations under `admittedCall(REASSERT)` with that early epoch, over a much longer window. Bind each write
   to its admitted context and define what a run does when the epoch moves under it.
3. **`LIFT_NOT_STATED` on a refusal.** A control plane refusal (4xx) that cannot succeed on repetition is reported as
   retryable. Distinguish the two. This changes a contract and needs approval.
4. **Optional database check of `lift_epoch`.** Whether a forward migration should require that the stored epoch equals the
   epoch of the admission needs its own owner decision; no migration is authorized by this scope.
5. **Gate.** Extend the architecture gate so that a recovery write that stores an epoch cannot take it from a read made
   before admission, with violating and compliant fixtures.
6. **Gate hardening left over from spec 008** (non-blocking observations of the final review, recorded in
   `specs/008-adr-026-modular-migration/evidence/c10-hardening.md`): `java.lang.invoke` and `jakarta.transaction` in the
   fenced-write restrictions, the transaction-manager exception by assignability, own `UnitOfWork` implementations and raw
   `DataSource` use in fenced services, writes of the admission setting from service SQL, and the unjudged POM features.

## Epoch-binding implementation checkpoint (2026-12-22)

- Items 1 and 2: the quarantine, reassertion pass and unfinished-operation resolution compare their original incident
  and epoch with the actual admitted context, before writes. A mismatch aborts rather than committing a stale result.
  The reassertion sender also matches the lease to its original run; it cannot label an earlier run with a later epoch.
  The owner reported the tests of these two patches passing.
- The third patch extends that invariant to synchronous Wallet and Ledger HTTP effects: an epoch accepted by the
  filter is checked again against the transaction's locked gate and admitted lease. The new deterministic tests place
  the transition between the filter and the actual owner use case with real PostgreSQL.
- Item 5: the named quarantine and restore record writers share `BoundRecoveryWrite.admitted`. The architecture gate
  requires this boundary and refuses direct writing UnitOfWork entry points in these writers; violating and compliant
  fixtures are included. This is a structural guard, not an exhaustive data-flow analysis. The governed lift retains
  its existing spec 008 comparison and regressions.
- Items 3 and 4 remain decisions for the owner. No lift refusal contract, schema or migration changes are included.
  Item 6 remains open as the non-blocking modular gate follow-up; this patch does not implement those observations.
- Third-patch execution, failing-baseline or mutation evidence where not already recorded, independent review, both
  full gates and their drills on the exact final commit remain to be recorded. This checkpoint is not G3 or G6 approval.

## Later evidence (2026-12-23)

Merged as PR #10 (`cc8d6dd`). Independent reviews and guard-removal test evidence are recorded in
[Spec 010 C0](../010-sports-events-markets/evidence/c0-baseline.md), which also records a further instance of the defect
class in Reconciliation recovery runs. Items 3, 4 and 6 stay open.

## Owner authorization: recovery-run epoch binding (2026-12-23)

The owner approved "Option 2, strictly limited to resolving F1" of the Spec 010 C0 review:

- trace `recordedFreezeSequence`, `recordFreeze` and `FREEZE_REGRESSION` first, including an obsolete baseline;
- bind recovery-run creation, evidence writes and completion to the original incident and epoch using the
  `AdmittedContext` of the admitted transaction;
- on an epoch change fail closed: never persist PASSED or submit successful evidence for the obsolete run; end it FAILED
  where admission permits, without relabeling it or blocking later attempts; keep the protective freeze;
- deterministic race tests against real PostgreSQL; ordinary reconciliation unchanged;
- a separate commit, a focused independent review and the required validation; then resume Spec 010 at T101.

Excluded: database migrations, dependency changes, financial business-rule changes, unrelated recovery refactoring, the
other registered findings, push and merge.

## Requirements to carry over

Reproduce each race against real PostgreSQL before fixing it; admission first in the transaction that writes; no remote call
inside a transaction; preserve refusal codes where consistent with the invariant and record every change of precedence;
independent security and recovery review; both gates and the drills on the exact final commit; no new sportsbook feature.

## Out of scope

Anything outside recovery admission, new services, schema changes without owner approval, and the historical behaviours
pinned in spec 008 (row lock timeout answer, resume answer for a finished operation, large-amount validation answer, sandbox
credential sharing).
