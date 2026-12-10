# ADR-025 — Scheduled routine reconciliation

- Status: **approved by the owner on 2026-12-08 (final closure mandate, section 8) at development level; implemented on
  2026-12-09.** Not production ready: see "What is not built" and "Claims that are not made".
- Date: 2026-12-09
- Owner: Danny Sequeira
- Affects: S29 Reconciliation (its own bounded context only), ADR-019 and ADR-020 (it must never become a recovery path)

## Context

Reconciliation ran only when a caller asked for it. A drift between the Wallet, the Ledger and Transactions that nobody
asked about stayed unseen. The owner asked for routine reconciliation on a schedule, inside the existing Reconciliation
bounded context, with these limits: configurable, explicit about which scopes it covers, protected against overlap in
one instance and across instances, with durable outcomes, bounded timeouts and retries, metrics and alerts, a safe start
and stop, and a clear line between routine reconciliation and the reconciliation of an incident recovery. A schedule must
never start a financial recovery, compensate a balance, lift a quarantine or reopen a fenced service, and must never
bypass a permission or an admission requirement.

## Decision

1. **A sweep is one pass over the scopes that the deployment lists.** The list is configuration
   (`ebenyra.reconciliation.schedule.scopes`, at most 200). There is no inventory of scopes in any owner, so nothing
   discovers them: a scope that is not listed is not examined, and nothing says otherwise. A schedule that is on with no
   scope does not start. The digest of the sorted list and its size are kept with each sweep.
2. **Routine, not recovery.** A sweep calls the ordinary `ReconciliationService.run` of each scope, which is the call of
   `POST /v1/reconciliation/runs`. It never asks for a run ticket, never states evidence to the control plane, never reads
   what only a recovery run reads, and never quarantines, lifts, reopens, reasserts, restores or compensates. The
   architecture gate enforces it: no class of a `schedule` package may depend on a type whose name carries Recovery,
   Reopen, Lift, Quarantine, Compensat, Reassert, Restore, Ticket or Evidence
   (`ArchitectureRules.routineSchedulingNeverReachesRecovery`, with a controlled violation and a compliant fixture).
3. **Its own principal, checked in the use case.** The schedule acts as a configured name (default
   `routine-reconciliation-schedule`) holding exactly one permission, `reconciliation:run:routine`. The use case asks for
   it before it does anything, and the principal refuses to be built with any other permission. Reconciliation had no
   permission check below its controllers; this is the first, and it covers only the schedule.
4. **Admission is not bypassed.** A sweep starts only while this service holds a valid lease of the phase `OPEN` or
   `LEGACY` (`SweepAdmission`, read from the lease that the fence monitor already holds). It stops at the first sign that
   the fence closed, records that scope as `FENCED` and does not force anything. Every write of a run is admitted by the
   fence and by the database trigger, as for any caller; the tables of the sweep hold no money and are not behind the
   admission trigger, so that a stopping instance can say that its sweep was interrupted while the gate is closed.
5. **One sweep at a time across instances, by a row lease with a fencing token.** `reconciliation_sweep` (migration V12)
   has a unique partial index that admits one `RUNNING` row. The identity column `sequence` is the fencing token: every
   write of a sweep names it, and the database refuses a write of a sweep that another instance replaced. The lease is
   renewed before each scope and its clock is the clock of the database. An expired lease is marked `ABANDONED` by the
   next instance that starts a sweep and by an instance at startup. A session advisory lock was rejected: a failover or a
   lost connection releases it while the work goes on (the "Locks" limit of the runbook).
6. **Durable outcomes.** `reconciliation_sweep_scope` is append only, one row per scope of a sweep: `PASSED`,
   `DISCREPANCIES`, `INCONCLUSIVE`, `RUN_FAILED` (each names the run), `ERROR`, `TIMED_OUT` or `FENCED` (none names a run).
   A sweep ends `COMPLETE` when every listed scope has a run, whatever the run found (coverage is not health: the
   discrepancy alert is the signal for findings), `PARTIAL` when a scope has none or the fence closed, `INTERRUPTED` when
   the instance was asked to stop, or `ABANDONED` when its lease ran out. A finished sweep never changes; the runtime
   role can update only status, lease and finish time of a running sweep, and the owner cannot rewrite history either.
7. **Bounded work.** Each attempt of a scope has a time limit (default 5 minutes) and is cancelled by interrupt when it
   passes it; a scope gets at most 3 attempts (limit 10) with a growing pause. The lease (default 25 minutes) is renewed before
   every attempt and must outlast two attempts and the longest pause, which start refuses otherwise. An interrupt does not stop a
   blocking call: a retry can briefly overlap the attempt that was cancelled, and the fencing sequence protects the sweep's
   bookkeeping, not the runs themselves. None of these is an approved threshold (ADR-010).
8. **Safe start and stop.** The schedule is off by default. It is a lifecycle bean that starts last and stops first. A stop
   lets the scope in progress finish (grace 15 seconds by default), marks the sweep `INTERRUPTED` and starts no other.
   After the grace the lease expires and another instance takes over.
9. **Metrics and alerts.** `ebenyra_reconciliation_sweeps_total{status}`, `..._sweep_scopes_total{outcome}`,
   `..._sweep_skipped_total{reason}`, `..._sweep_duration_seconds`, `..._sweep_uncovered_scopes`,
   `..._sweep_last_complete_timestamp_seconds`, `..._sweep_last_ended_timestamp_seconds` and `..._sweep_enabled`.
   Alerts: `ReconciliationSweepStale` (a schedule that is on and has covered every listed scope in no sweep for two hours,
   or never) and `ReconciliationScopeFailed` (a scope with an error or a timeout).

## Claims that are not made

- A sweep does not detect a restore that nobody declared. A routine run finds drift between the owners, which a restore
  may or may not cause, and it says nothing about what it was not asked to run.
- A sweep that is `COMPLETE` does not say that the scopes agree. It says that each listed scope has a run.
- No claim of exactly-once across instances beyond what the unique index and the fencing sequence give, and no claim of
  behaviour under load.

## What is not built

- A scope inventory. The owners do not offer one, and inventing one here would be a house rule.
- Pacing by load, a per-scope schedule, or different intervals for different scopes.
- A cancelled run is interrupted, not rolled back: the run records itself as `FAILED` when its calls end, and the sweep has
  already recorded `TIMED_OUT`. A run that a crash leaves `RUNNING` stays so (the runbook limit "Runs"); a sweep does not
  end it.
- The permission check of the schedule is built from its own configuration, so it cannot fail today: it exists so that no other
  caller can use the use case, not as a control against the schedule itself. A run that started while the fence was open keeps
  writing and freezing until it ends: admission is checked before each attempt, not per wallet, and freezing is the safe direction.
- The schedule does not open an incident or alert a person by itself; the metrics and alerts above do.

## Consequences and rollback

Additive: one migration (V12), one use case, one inbound adapter, five outbound adapters and a rule. Rollback is to leave
the schedule off (the default) or to remove `EBENYRA_RECONCILIATION_SCHEDULE_ENABLED`; the tables stay.

## Approval

Approved by the owner on 2026-12-08 for the development level described here. Not an approval for production use.
