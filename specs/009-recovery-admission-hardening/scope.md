# Spec 009 (proposed scope): Recovery Admission Hardening

Status: proposed scope only. Not approved, not started. To be taken after PR #9 (spec 008) is merged. The constitution's
two-approval workflow applies: this scope, then a spec, plan and tasks, then owner approval before any production code.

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

## Requirements to carry over

Reproduce each race against real PostgreSQL before fixing it; admission first in the transaction that writes; no remote call
inside a transaction; preserve refusal codes where consistent with the invariant and record every change of precedence;
independent security and recovery review; both gates and the drills on the exact final commit; no new sportsbook feature.

## Out of scope

Anything outside recovery admission, new services, schema changes without owner approval, and the historical behaviours
pinned in spec 008 (row lock timeout answer, resume answer for a finished operation, large-amount validation answer, sandbox
credential sharing).
