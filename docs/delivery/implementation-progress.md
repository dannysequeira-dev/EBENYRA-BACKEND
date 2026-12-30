# Implementation progress

Checkpoint for anyone, human or model, resuming the work. Read this after `CLAUDE.md`. All evidence
below is from local runs with synthetic data. It is not a production or regulatory claim.

Last updated: 2026-12-30. Branch: `feat/spec-012-identity-access-tenancy`.

## Spec 012 (2026-12-30)

The owner lifted the suspension of functional expansion for Spec 012 only and authorized C0 to C7 with local commits and
no push ([mandate](../../specs/012-identity-access-tenancy/owner-mandate.md)). Resume from
[tasks](../../specs/012-identity-access-tenancy/tasks.md) and `specs/012-identity-access-tenancy/evidence/`.

## Current status (2026-12-23)

Spec 008 is merged (PR #9, `0d6f367`) and the Spec 009 epoch-binding slice is merged (PR #10, `cc8d6dd`). Text below that
calls them unmerged or pending is historical. Spec 009 items 3, 4 and 6 are deferred, not closed. Spec 010 is approved;
C0 evidence is in [c0-baseline](../../specs/010-sports-events-markets/evidence/c0-baseline.md) and the journal in
[progress](../../specs/010-sports-events-markets/evidence/progress.md).

Spec 010 materializes S06, S07 and S10 (ORM-first for S06 and S10, JDBC for S07), with local commits only and nothing
pushed. Operation, limits and the handoff are in [sports-events-markets](../operations/sports-events-markets.md). The
sentence further down that says no ORM service is materialized is historical.

**Owner decisions of 2026-12-10 supersede every "open for the owner" statement below** (ADR-024 D1 to D5, the evidence defaults, the lift
and the anchor): see the ADRs and [release-blockers.md](release-blockers.md), which is the one list of what stays open for production.

## Spec 008: ADR-026 modular migration (2026-12-13 to 2026-12-14)

Structural migration of the existing services to the modular layout ([spec](../../specs/008-adr-026-modular-migration/spec.md),
[evidence](../../specs/008-adr-026-modular-migration/evidence/)). Pending owner review and merge. No G3/G6 sign-off.
This entry supersedes the "next" wording of the 2026-12-10 checkpoint below.

| Checkpoint | Commit | Content |
|---|---|---|
| C0 | `44333d5` | approved spec, plan, tasks and baseline evidence |
| C1 | `4744b25` | characterization of HTTP, persisted, bean, meter, migration and fingerprint contracts |
| C2 | `3fc7610` | shared libraries split into `common` and `infrastructure` |
| C3 | `e2deb35`, `ed778e4` | module graph and modular Rich rules; review gaps closed |
| C4 | `081747d`, `31abea9` | Wallet modular; receipts in their own document record |
| C5 | `a25fda2` | Ledger modular |
| C6 | `917658d` | Transactions modular |
| C7 | `ce5a86b` | moderate services verified after the split |
| C8 | `b91d760` | legacy Rich allowance removed |
| C9 | `584c455` | final-review fixes |
| C10 (Amendment 1) | `4172b91`, `5099f89`, `70e7842` | quarantine lift admission and the `UnitOfWork` allow list; receipt, DTO and semantic-package boundaries; per-module infrastructure dependencies; documentation consistency (T10.7); T10.8 and T10.9 are still open |

| Point | Gate results recorded in the evidence files |
|---|---|
| Baseline `f8f54e0` | local and image gates exit 0; 1235 executed tests |
| C2 | local gate (400 end-to-end tests) and image gate passed, as reported by the session that ran them |
| C3 | build with `-DskipITs` and clean-repository build succeeded; full gates not run at this checkpoint |
| C4, C5, C6 | local and image gates exit 0 on the committed trees (400 end-to-end tests each) |
| C7 | image gate passed on its tree; Recovery Control unit 158 and integration 202 tests in every local gate since C2 |
| C8 | build with `-DskipITs` and lint passed; integration tests and both gates not run at this checkpoint |
| C9 fixes | `docker compose run --rm test` succeeded, 1499 tests, no failure or skip; both gates on the final commit are reported with the hand-over |

Independent reviews recorded in the evidence: C3 (architecture), C4, C5 and C6 (financial, security and recovery),
C7 (recovery and security). The C2 security review is ticked in the tasks without a recorded result. The final
architecture, security and money reviews, their fixes in `584c455` and the re-review are reported by the owner's
session; the fixes are in [c9-review-fixes](../../specs/008-adr-026-modular-migration/evidence/c9-review-fixes.md).
Deviations that need an owner decision are in
[c9-acceptance](../../specs/008-adr-026-modular-migration/evidence/c9-acceptance.md); the `UnitOfWork.call` gap it records
was closed by `4172b91` ([c10-lift-admission](../../specs/008-adr-026-modular-migration/evidence/c10-lift-admission.md)),
and the other C10 corrections are in [c10-boundaries](../../specs/008-adr-026-modular-migration/evidence/c10-boundaries.md)
and [c10-dependencies](../../specs/008-adr-026-modular-migration/evidence/c10-dependencies.md). Both gates on the exact
final commit are T10.9 and have not been run for C10.

**Rollback:** revert the checkpoint commits in reverse order (newest first). No database, schema or wire format changed,
so the previous code runs against the same data. After switching, delete any stale `services/*/target`.

## Next architecture checkpoint — 2026-12-10

The owner approved the target direction in [ADR-026](../adr/ADR-026-modular-service-architecture.md).
The foundation PR #5 was merged into `main` at `3d9da04eb8c6e462a74b2536994b061ef62ed716`.
The previous checkpoint below is historical evidence, not an instruction to resume feature work.
Functional expansion is paused. Next: re-inventory HEAD, prepare and obtain approval of the
scoped migration spec/plan/tasks in [architecture migration handoff](architecture-migration.md).
Wallet, Ledger and Transactions require the modular Rich layout; Reconciliation and Recovery
Control retain their assigned moderate profile. No service migration or new gate implementation
is complete merely because the ADR exists. Preserve prior test evidence and release blockers.
[ADR-027](../adr/ADR-027-service-persistence-strategy.md) separately approves ORM-first/hybrid
persistence for S01, S03, S06, S10 and S15; none is materialized. Existing JDBC remains unchanged.

## Resume checklist: recovery fence (ADR-019, ADR-020)

Commits in order, each through the pre-commit hook. Update this list in the same commit.

| Commit | Content | State |
|---|---|---|
| A | Review findings M1, M3, L1 to L7 | done: `da8caa9` |
| B | Platform fence client, shared reopening verifier, two ArchUnit rules | done: `851c153` |
| C | Gate migrations, admission triggers, wiring in four services, `RecoveryFenceIT` | done: `2233622`, with the sandbox bootstrap and BusyBox fix in the commit after it; image gate passed |
| D | Transactions modes, workers, intake last, `FenceRaceIT` | done: `73d437c`; image gate passed |
| 10 | Recovery evidence of Reconciliation (recovery runs, freeze regression, evidence statement) | done: `7c9261d` |
| 11 | Review fixes L4, M2, L5; reassertion, quarantine, escalation, legacy policy; restore tests | done in the commit that carries this line (see its message); the six restore ITs and the gate passed |
| 12 | Scripts, drill, runbook, metrics, alerts, dashboard panel | done: `2a8e898`; `sh scripts/check-images.sh` passed before it (see below) |
| 13 | Review of the fence, second round: M1, M3, M4, L1 to L3, L6 to L10 (L4, L5, M2 were fixed in commit 11) | done: `fb44101`, gate passed ([evidence](#review-of-the-fence-second-round)) |
| 14 | The missing spec-14 tests: restores through the whole fenced procedure, and one authorized reopening through the real control plane | done in the commit that carries this line ([evidence](#commit-14-the-spec-14-tests-2026-12-03-synthetic-data)) |
| 15 | Third review, High H1: a recovery run examines every wallet that Transactions records | done: `9ee8938` ([evidence](#review-of-commits-7c9261d-to-2a8e898-third-round)) |
| 16 | Third review, High H2: quarantine proposals per finding, equality check in the control plane, quarantine applied only after the control plane kept it | done: `d92da52` (same section) |
| 17 | Third review, Medium and Low in code: M1, M2, M4, M6, L1, L7 | done: `236745f` (same section) |
| 18 | Third review, scripts: M3, M5, L5, and the drill extended | done: `f81c546` (same section) |
| 19 | Third review, L2 to L4, L6, document overstatements, missing tests; then the image gate | done in the commit that carries this line (same section) |
| 20 | Fourth review, code: N2, H2-a, N1, H2-b, H2-c, M6 gap, outage as retryable | done in the commit that carries this line ([evidence](#fourth-review-of-commits-9ee8938-to-5f588d2-2026-12-04-synthetic-data)) |
| 21 | Fourth review: T1 against the real control plane, documents and known limits; then the image gate | done in the commit that carries this line (same section) |
| H1 | Recovery of a checkpoint that holds unfinished operations (ADR-024). Slice H1-A: ADR, admission mode `RESOLVE`, read-only owner receipt endpoints. Later slices: Transactions resolution logic, control-plane evidence | **resolved at development level for what the tests prove** (ADR-024): slices H1-A (`5350ac3`), H1-B (`11e77c7` by its subject) and H1-C (`0827565` by its subject) committed; slice H1-D (the drill recovers the original checkpoint, the matrix tests, the docs) in the working tree, not committed ([evidence](#adr-024-slice-h1-d-2026-12-09-synthetic-data)); D1 to D5 open for the owner |
| LIFT | Governed quarantine lift (ADR-021), approved by the owner on 2026-12-09 with restrictions, built at development level | in the commit that carries this line ([evidence](#s-lift-governed-quarantine-lift-adr-021-2026-12-09-synthetic-data)); the drill lifts the quarantine in step 15 |
Next exact task: none of the third review is open except the limits listed in its section. Run `sh scripts/check-images.sh` after any later commit.

Not built yet: detection of a restore of the control plane database and of a rollback of the whole stack (the anchor of ADR-023 exists with a sandbox adapter only, see S-ANCHOR; no independent anchor is deployed), production signing and key custody, off-site backup storage, a
backup scheduler, point-in-time recovery, and paging of the new reconciliation reads.

### Commit 10: evidence (2026-12-03, synthetic data)

`RecoveryEvaluatorTest`, `RecoveryRunEvidenceTest` and `RecoveryRunServiceTest` cover each check,
the digest and the run rules. `RecoveryEvidenceIT` (6 tests) runs the real owners: a healthy scope
passes and states evidence that the control plane's own parser reads; a refused statement is
reported; an unreadable owner ends the run `FAILED`; an operation that Transactions forgot is
`UNKNOWN_OPERATION` and its wallet is frozen; the same key with another amount is `INTENT_MISMATCH`;
a freeze lost in a Wallet restore is found as `FREEZE_REGRESSION` and applied again. The stand-in
control plane keeps the statements: the real evidence endpoint is not called by these tests.

### Commit 14: the spec-14 tests (2026-12-03, synthetic data)

No file of the repository lists "spec-14"; the items below are those named when the work was handed over. Each is
either covered by a test that already existed, and then no new test was written, or by a new one.

| Item | Test |
|---|---|
| Competing release after a Transactions restore, through reassertion and quarantine | New: `RestoreUnderFenceIT.aReleaseThatCompetesWithAForgottenWinIsRefusedAndTheWinCompletesOnce`. Fence raised, Transactions restored to before a journaled win, recorded steps reasserted, recovery run, quarantine with the original intent, reopening; then the release is `REJECTED HOLD_DECIDED` and the win completes once. The unfenced version of the case is `TransactionsRestoreIT.aForgottenJournaledWinCannotBeFollowedByARelease` |
| Missing hold | Existing, no new test: `WalletRestoreIT.aLostHoldIsNeverReportedAsPassedAndFreezesTheWallet` and `aDeclaredRestoreRollsTheLostCreditAndHoldForward` (under the fence) |
| Duplicates | New: `RestoreUnderFenceIT.aSecondReassertionAppliesNothingAndDuplicatesNothing`; existing: the retries of `TransactionsRestoreIT` |
| Concurrent conflicts | New: `RestoreUnderFenceIT.competingDecisionsSentTogetherSettleTheForgottenStakeExactlyOnce` (nine concurrent decisions on the quarantined stake: one journal, the stake settled once). "Exactly once" is what this run observed; the effects are deduplicated by derived identity, as the race analysis of ADR-020 says. Existing: the concurrency tests of `FinancialKernelIT` |
| Stale epoch refused | Existing: `RecoveryFenceIT.staleEpochHeaderRefused`; new: `aLeaseThatIsStillValidDoesNotAdmitOnAGateOfAnotherEpoch` and, against the real control plane, the stale header check of `RealControlPlaneIT` |
| One authorized reopening against the real control plane | New: `RealControlPlaneIT`. It starts `recovery-control` in the test JVM on its own database, runs the sandbox bootstrap program (`scripts/recovery-bootstrap`) to generate every key at run time in a temporary directory that is deleted afterwards, starts the four services in fresh databases with only the public state key and the root fingerprints, runs the bootstrap `open` (trust document, incident, restore declaration, evidence, two approvals, reopening) and checks that the services were closed before, open after verifying both approvals themselves, take a deposit, and refuse a command of another epoch |

What `RealControlPlaneIT` does not prove: the two authorities and the evidence statements of Transactions and
Reconciliation are played by the bootstrap program, as in the sandbox, and not by the services' own reassertion and
recovery runs; there is no signing tool and no custody of keys; the incident restores nothing.

### Review of commits 7c9261d to 2a8e898, third round (2026-12-03, synthetic data)

An independent static review found no Critical, two High, six Medium and seven Low findings, document overstatements
and missing tests. The plan is five commits, ordered by risk: 15 (H1), 16 (H2), 17 (M1, M2, M4, M6, L1, L7 in code),
18 (M3, M5, L5 in the scripts and the drill), 19 (L2, L3, L4, L6, the documents and the missing tests). This table
records only what each commit really did.

| Finding | Fix | Test |
|---|---|---|
| H1 a run only checked the wallets that the Wallet lists | Transactions lists the wallets that it records operations for (`GET /v1/money/reconciliation/wallets`, paged). A recovery run lists them first, then the Ledger accounts, then the Wallet's wallets, and a wallet that Transactions records and the Wallet does not list is a `MISSING_EFFECT` finding (it cannot be read or frozen). The Ledger accounts without a wallet were already `ORPHAN_LEDGER_ACCOUNT` findings. The database check that a run with in-flight or inconclusive wallets is not `PASSED` already existed in the first migration of the table (`CHECK` of `V1`); it was not added again, and a test now shows it for recovery runs | `RecoveryRunServiceTest` (zero listed wallets with a Transactions record is `DISCREPANCIES` and nothing is frozen; the listing order; an unreadable listing fails the run), `RecoveryEvidenceIT.aWalletThatOnlyTransactionsStillRecordsIsNeverPassedOver` (Wallet and Ledger restored to before the wallet existed, Transactions still holding its deposit and reservation: `DISCREPANCIES`, one `MISSING_EFFECT`), `RecoveryEvidenceIT.aRecoveryRunThatIsNotCleanCannotBeStoredAsPassed`. Run once against a deliberately broken `ReconciliationService` (the recorded wallets replaced by an empty list): three unit tests failed and the integration test failed with the run `PASSED` instead of `DISCREPANCIES`; the file was restored and `cmp` showed it identical to the copy taken before |

| H2 quarantine content was never checked, could not be lifted, and the control plane matched only the finding id | Reconciliation derives per finding the quarantine that may stand for it (`QuarantineProposal`: category, subject, the one operation that may complete it, the intent fingerprint), stores its text with the finding (`discrepancy.quarantine_proposal`, shown by `GET /v1/reconciliation/discrepancies`) and states its SHA-256 in the run statement (`finding`, `finding-kind`, `finding-proposal`; the digest because a statement value is at most 128 characters). The control plane keeps a quarantine only if a kept run names its finding and the quarantine's digest equals the proposal (`QUARANTINE_WITHOUT_FINDING`, `QUARANTINE_MISMATCH`), and a run counts as resolved only when every finding has an equal quarantine. A lost effect of an operation that Transactions reports `SUCCEEDED` has the proposal `-` (`QUARANTINE_NOT_ALLOWED`): it cannot become eligible by quarantine, only by a later run that no longer finds it. So do findings of the kinds without a derivable quarantine (duplicate settlement, money mismatches, freeze regression, a hold decided by nobody). Transactions states a quarantine to the control plane first and applies it only after the control plane kept it (`QUARANTINE_NOT_KEPT` otherwise). **A governed lift with two approvals is not built**: a quarantine that was kept stands for ever, and only a forward change of the data or a new migration can end it. This is a remaining High-impact limit: a wrong but proposal-conforming quarantine cannot be undone by an operator | `EvidenceSetTest` (mismatched subject, expected operation, intent and category refused; a lost effect of a succeeded operation never eligible through quarantine; a quarantine without a finding refused), `IncidentLifecycleIT.aQuarantineThatIsNotTheProposalOfItsFindingIsRefusedAtTheEndpoint` (real endpoint), `RecoveryEvaluatorTest` (the proposals), `RecoveryRunEvidenceTest`, `QuarantineServiceTest` (nothing applied when not kept), `QuarantineTest` (`RESERVATION_UNDER_RECOVERY`, `IDEMPOTENCY_CONFLICT`), `RestoreUnderFenceIT.aReservationUnderRecoveryRefusesACompetingDecisionAtTheApi`, `MismatchedCheckpointsIT` (the proposal equals the values quarantined; `IDEMPOTENCY_CONFLICT` code) |

| H2 proof that the new defence can fail | The check of `EvidenceSet` was broken on purpose (the quarantine no longer compared with the proposal, a finding without a proposal no longer refused) and `EvidenceSetTest` and `IncidentLifecycleIT` were run once: `aQuarantineResolvesAFindingOnlyWhenItEqualsTheProposalOfTheRun`, `aLostEffectOfASucceededOperationCannotBecomeEligibleThroughQuarantineAlone` and `aQuarantineThatIsNotTheProposalOfItsFindingIsRefusedAtTheEndpoint` failed. The file was restored and `git diff` showed it identical to the commit | the three tests named |
| M1 reassertion evidence named no scope | The pass statement carries `scope` (`ALL` or `tenant.book`) and `retrying`; the control plane requires the final pass to be over `ALL` and without steps to retry | `EvidenceSetTest` (`aPassOverOneScopeNeverEndsReassertion...`, `aPassThatStillHasStepsToRetryEndsNothing`), `IncidentLifecycleIT.aReassertionOfOneScopeOrWithStepsToRetry...` |
| M2 temporary failures became permanent escalations | No answer, a server error and a failed send are `RETRY`; a refusal is `RETRY` while its pass progressed and `ESCALATED` only in a pass without progress; `settled` needs no progress and nothing to retry; a later pass that applies the step of an escalation appends a resolution (`recovery_escalation_resolution`, statement `ebenyra-recovery-escalation-resolution/1`), and the escalations that stand are the raised ones minus the resolved ones. The Ledger-first order (L3) is unchanged | `ReassertionServiceTest` (owner unavailable then recovered: no escalation, settled only after success; refusal during progress; refusal without progress; supersession; legacy), `EvidenceSetTest` (`anEscalationThatALaterPassSupersededNoLongerStands...`). Not shown by an integration test with a real unavailable owner |
| M4 the database gate was wider than the application gate | Wallet `V8` and Transactions `V9`: `REASSERT` no longer inserts a wallet, a release request, an operation or a reservation; the quarantine needs the lease phase `RECONCILING` in the database; a row trigger lets `FREEZE` change only the freeze columns. `WalletRestoreIT.aReassertionIsRefused...` used an insert of a wallet for its phase checks, which a reassertion may no longer do; it now uses an update of wallets for the same checks | `RecoveryFenceIT` (`aReassertionCannotCreateAnOperationAReservationAWalletOrAReleaseRequest`, `aFreezeCanChangeNothingButTheFreeze`, `aQuarantineIsAdmittedByTheDatabaseOnlyWhileTheLeaseIsReconciling`) |
| M6 tenant isolation and incident binding | A reassertion without a scope needs `money:restore:reassert:all`; reassertion and quarantine refuse an incident that is not the one in the verified lease (`INCIDENT_MISMATCH`) before anything is written (`AdmissionGate.currentIncident`); a finding identifier kept under another incident is `QUARANTINE_CONFLICT` | `RestoreUnderFenceIT.aCallerOfOneScopeCannotReassertEveryScopeAndAnotherIncidentIsRefused...`, `ReassertionServiceTest`, `QuarantineServiceTest`. The stand-in control plane names an incident in every lease; the real one names `-` while no incident exists, and then no recovery command is accepted |
| L1 freeze regression after a governed release | A freeze applied again after a regression is recorded as a baseline (`wallet_freeze_record.baseline`); the wallet is judged by the sequences recorded since the latest baseline | `RecoveryEvidenceIT.aGovernedReleaseAfterARegressionIsNotARegression` (sequences 1 to 3 recorded, restore to 0, frozen again at 1, released by two people, no regression) |
| L7 concurrent reassertion | A PostgreSQL session advisory lock on the incident, held for the length of a call (`IncidentLock`) | `RestoreUnderFenceIT.twoConcurrentReassertionsOfOneIncidentNumberTheirPassesOnceEach` |

| M3 the restore did not tie the set to the declared checkpoint | `restore-coordinated.sh` takes the checkpoint sequence; the manifest must equal the one registered at that sequence and the incident's declaration (new reads: `GET /checkpoints/registrations/by-sequence/{sequence}`, `GET /incidents/{id}` with `checkpointDigest`); `FENCED` or `RESTORING` with that declaration only; `ALLOW_OPEN` only for `sandbox` and `local-sandbox`; each database is restored into a temporary one, its facts (migration, gate, watermark, fingerprint) are compared with the manifest, and it replaces the old one by rename only then; after the start every gate must stop being `OPEN` | `CheckpointRegistrationIT` (read by sequence), `IncidentLifecycleIT` (read of the incident), the drill (restore of an unregistered checkpoint, of a set that is not the registered one, and the switch outside the sandbox, each refused). A restore through a real incident with a declaration is not exercised by any test: the drill uses the open-sandbox switch. The wait for fenced gates runs only outside the drill and is not exercised |
| M5 two-credential verification verified nothing | `verify-backup.sh` (verifier credential only) restores the dumps in scratch databases of its own, compares every fact with the manifest, recomputes the report and attests its own digest; `register-checkpoint.sh` no longer holds the second credential | the drill: attestation of another report is refused `VERIFICATION_MISMATCH` (409), the registrar verifying (403; the answer carries no code, so the code is not shown there, and the rule `SEPARATION_REQUIRED` is tested by `CheckpointRegistrationIT`), a set with a changed dump is not verified, a manifest that is not canonical `MALFORMED_MANIFEST` (400) |
| L5 scripts | The credential travels on the standard input of the call (`nc` in the container) and is no argument of any command; names in the manifest are checked against `[A-Za-z0-9._-]`; the four gate epochs must be equal; the fingerprint covers functions, triggers, privileges and sequences too; the dumps of a failed backup, and of the drill, are removed | the drill (a creator name with a quote is refused; the restored fingerprint equals the manifest's). Not shown: that the removal on failure works for a failure in the middle of a backup |

Assertions changed in commit 17 because they encoded the behavior that the findings change: `InterruptedRecoveryIT` (an owner
that does not answer: it asserted two escalations that stay on record; it now asserts none, a positive `retrying`, a call
that is not settled, and `RETRY` steps on record, and the second call still settles), `WalletRestoreIT.aReassertionIsRefused...`
and `DatabaseGuaranteesIT.aTemporaryTableNamedLikeTheGate...` (they used the insert of a wallet by a reassertion, which M4
removed; they now use an update of wallets for the same phase checks), and the pass statements of `EvidenceFixtures` and
of the sandbox bootstrap (two new fields). The spotbugs gate flagged a stored `DataSource`; `JdbcIncidentLock` now takes an
`ObjectProvider<DataSource>` and no exclusion was added.

| L2 legacy policy | Stated: a `LEGACY` quarantine is evidence only and blocks nothing (runbook, ADR-019). **Not built:** matching on caller, type and key, and the backfill of `identity_version = 1` for rows whose identifier is the derived one. The backfill would need the derivation of `DerivedId` in a migration, and an append-only guard refuses a rewrite of the version | none (documented; the test asked for, "a legacy row whose id is derived is classified version 1", is not written because the classification is not built) |
| L3 Ledger-first order | Documented in the runbook: the order reverses some saga preconditions and can leave a visible divergence for a person. The order is unchanged because the specification mandates it | none |
| L4 evidence | A run states at most 5,000 findings and the control plane accepts a statement of 1,048,576 bytes (it was 65,536, which about 250 findings of the new format would have exceeded); beyond the limit the run is `FAILED` and states none. A routine freeze no longer fails the run when the Wallet cannot give its freeze evidence afterwards. The runbook no longer says that the next call states a lost run statement again. **Not built:** the control head and the checkpoint digest in the digest of a run, the agreement of the gates that the owners report, and chunking of a statement | `RecoveryRunEvidenceTest` (a statement of 5,000 findings is below the limit, and the boundary), `RecoveryRunServiceTest.aRoutineRunSurvivesAWalletThatCannotGiveItsFreezeEvidenceAfterTheFreeze`. The wiring that turns more than 5,000 findings into a `FAILED` run is one condition and has no test of its own |
| L6 metrics | Any number of listeners hear a refusal; the alert `RecoveryEpochSkew` ignores a service without a lease (epoch -1), which has its own alert | `FenceMonitorTest.everyListenerIsToldOfARefusal`; the alert is checked for syntax by the image gate and not exercised |

**Tests asked for by the review that are not written, and why.**

| Test | Why not |
|---|---|
| A competing release or bind during reassertion is escalated and does not overwrite | Covered in part by `RestoreUnderFenceIT.aReleaseThatCompetesWithAForgottenWinIsRefused...`; a separate test of an owner that holds another effect during reassertion needs an owner state that no existing fixture builds |
| End-to-end duplicate settlement | The Ledger refuses a second settlement journal for a reservation with a unique index, so the state cannot be built; the check is shown by `RecoveryEvaluatorTest` on readings |
| Stale epoch in the middle of a reassertion against the real control plane | `RealControlPlaneIT` runs one incident with the bootstrap program as the authorities; a second incident in the middle of a reassertion needs more of the program than exists. The stale-epoch refusals themselves are tested (`RecoveryFenceIT`, `RealControlPlaneIT`) |
| Agreement of the gates that the sources report (`gateDisagreement`) | The feature is not built |
| Restoring a set that is not the declared checkpoint through a real incident; the drill switch outside the sandbox | The drill runs them against the open sandbox through the image gate; no test runs a restore under a real declaration |

A timing dependent assertion was found by the gates of commits 15 and 16.
`RestoreUnderFenceIT.competingDecisionsSentTogether...` failed in three full or targeted runs of four (`settled` was 0
in each) and passed when run alone. Commit 15 first loosened it from status 200 to 200 or 202, which was not the cause.
The failing run of commit 16, with the answers printed, showed it: eight answers were 409 `RESERVATION_STATE` (the
reservation was `FINALIZE_PENDING`) and the ninth was the rejected loss that held it. Three concurrent wins can all
meet the window in which a loss or a cancellation holds the reservation, which is correct behavior (one decision at a
time, the loser is rejected `HOLD_DECIDED` and the reservation returns to `RESERVED`). The positive count of accepted
wins was therefore removed, and the checks around it were tightened: every 409 must be `RESERVATION_STATE`, every
rejection must be `HOLD_DECIDED`, and the forgotten operation itself is never the rejected one. The assertions on the
outcome are unchanged: the forgotten win sent again completes, one journal for it, one settlement journal for the
reservation, the balance and reconciliation.

### Review of the fence, second round (2026-12-03, synthetic data)

The independent review of the fence found no Critical or High finding. Its Medium and Low findings were fixed
as follows. L4, L5 and M2 were fixed in commit 11.

| Finding | Fix | Test |
|---|---|---|
| M1 admission order | `JdbcAdmissionGate` reads the gate `FOR SHARE` first, which starts the server transaction and its timeout, and only then relies on the lease. A rule that also refuses a lease with less time left than the transaction timeout was **not** added: the control plane already waits for the lease time plus the transaction timeout, so the extra rule adds no safety, and with the default 10 second lease and 5 second interval it would refuse admissible work | `JdbcAdmissionGateTest` (a clock that passes lease expiry between the read and the check refuses; the read is made before the lease is consulted) |
| M3 timeout mismatch | `FenceTiming` refuses a transaction timeout below `FenceTimeouts.SERVICE_TRANSACTION_TIMEOUT` (5 s); `init-service-dbs.sh` sets `transaction_timeout` on every runtime role (`EBENYRA_APP_TRANSACTION_TIMEOUT`, set in both Compose files); ADR-020 says "carried by the role and stated on the connections" | `FenceTimingTest`; `DatabaseGuaranteesIT.theRuntimeRolesAndTheConfigurationOfEveryService...` (role value and the four `*.yml` files agree with the constant). `IncidentLifecycleIT` now uses 5 s and expects the quiet period of 8 s, because the shortest allowed timeout is now 5 s |
| M4 races | Two deterministic tests in `RecoveryFenceIT`: an admitted transaction holds the gate while `FenceCoordinator.tick()` runs in another thread, and the test waits (through `pg_stat_activity`) until the gate `UPDATE` is blocked on a lock, checks that nothing is committed, releases, and checks the change; a lease that is still valid does not admit on a gate of another epoch (`RECOVERY_EPOCH_MISMATCH`) | `aChangeOfTheGateWaitsForATransactionThatWasAdmittedBefore`, `aLeaseThatIsStillValidDoesNotAdmitOnAGateOfAnotherEpoch`. Run once against a deliberately broken `JdbcAdmissionGate` (`FOR SHARE` removed, epoch comparison removed), both **failed**: `The change of the gate was not waiting for the admitted transaction` after 15 s, and `expected: "RECOVERY_EPOCH_MISMATCH" but was: "RECOVERY_IN_PROGRESS"`. The file was then restored and the tests passed |
| L1 owner role | `BEFORE TRUNCATE` refusal on every table of the four services (forward migration, generated for each table), ADR-020 and the runbook say honestly that the owner can still drop or disable a trigger | `DatabaseGuaranteesIT.noTableOfAFinancialServiceCanBeTruncatedByItsOwner` lists the tables and fails for a table without the trigger |
| L2 search path | The `recovery_*` functions carry `SET search_path = <schema>, pg_temp`; `REVOKE TEMPORARY` from the runtime roles is explicit in provisioning. The functions are not schema-qualified in their text, because the schema is a deployment choice; the function setting has the same effect | `aTemporaryTableNamedLikeTheGateCannotFakeAnOpenGate`, `theRuntimeRolesCannotCreateTemporaryTables`, `everyFunctionOfTheGateResolvesNamesInItsOwnSchemaBeforeAnyTemporaryOne`. A later `CREATE OR REPLACE` of such a function clears the setting, and the last test catches it |
| L3 gate backwards | The gate trigger refuses a control head whose sequence is lower or that is not `<sequence>:<digest>`; `FenceCoordinator` neither follows nor applies a lease whose head is behind the gate and fences the service | `theDatabaseRefusesAGateThatGoesBackToAnEarlierControlHead`, `aLeaseBehindTheGateIsNotFollowedAndLeavesTheServiceFenced`, `FenceCoordinatorTest`. The stand-in control plane now moves its head forward with every change of state |
| L6 header filter | `RecoveryEpochHeaderFilter` matches the way Spring routes (parsed request path, decoded segments, path parameters dropped) | `RecoveryEpochHeaderFilterTest` with `;x=1` and encoded variants |
| L7 legacy | The state before epoch 1 is refused when the event table of the gate shows an epoch from 1; the runbook has a section "After the first reopening" that raises `EBENYRA_RECOVERY_EPOCH_FLOOR`. A database restored to before epoch 1 under a control plane at epoch 0 is stopped only by that configured floor | `FenceMonitorTest` |
| L8 malformed state | `FenceMonitor.refresh` also catches `RuntimeException` and removes the lease at once | `FenceMonitorTest.aStateThatCannotBeParsedRemovesTheLeaseAtOnce` |
| L9 freeze during restore | Documented as a known limit in ADR-020 and the runbook; `FREEZE` stays admitted in every phase | none |
| L10 documents | ADR-020, the control plane card and this file no longer say that nothing is fenced or that no service obeys a lease; "finished exactly once" no longer overclaims; the start-order comment of `FenceCoordinator` is corrected (it starts after the web server, and a request before the first round is refused for lack of a lease); the test is now `incidentWithInFlightOperationsAdmitsNothingNewAfterAcknowledgement` | none |

Weaknesses that remain: the owner role can drop or disable the guards; a compromised runtime role can reset
`transaction_timeout`, write the gate row and set the admission value; a restore within the current epoch is not
detected; the quiet period of the control plane rests on comparable clock rates; a control head is
compared as a number only, not against the control log; and the `recovery_*` functions need `SET search_path` again
whenever they are replaced.

### Evidence of the recovery fence (2026-12-03, synthetic data)

| Command | Result |
|---|---|
| `sh scripts/check-local.sh` through the hook of each commit | Passed. Gate of commit 13 (`fb44101`): 80 platform, 120 architecture and 294 financial integration tests, 0 failures, 0 skipped; the control plane has 78 integration tests. Commit 14 adds four integration tests (`RestoreUnderFenceIT` 3, `RealControlPlaneIT` 1), each run alone before the commit with 0 failures; the totals of its own gate are not recorded in this file |
| `sh scripts/check-images.sh` after commit C and after commit D | Passed: the sandbox is opened through the real control plane with keys generated for the run, owner effects without or with another epoch are refused, every database restores identically, SIGTERM drains, no fixable HIGH or CRITICAL finding. The first run after C found CVE-2026-140044 in the BusyBox packages of the base image; the images now require the fixed packages |

**Known weaknesses of this slice.** The stand-in control plane of the integration tests is not the real
one: the real one is exercised by its own tests and by the image gate, which opens the sandbox
through it. A compromised runtime role can write a gate row and the admission setting itself.
`transaction_timeout` is a setting of the role and a compromised role can reset it. Restores within
the current epoch are detected only when the reported watermark is below the floor (S-WM, see its section); the rest are not. A service that moves its
gate has no lease for a moment, so a request in that moment is refused and retried. `FREEZE` may touch
only the freeze columns of `wallet_account` since commit 17. A deliberate defect was not run against `FenceRaceIT`. No reviewer has
read commits A to D.

## Where things stand

| Phase | State |
|---|---|
| 001 technology | ADR-013 to 016 recorded. No benchmark, broker or license comparison. |
| 002 F0 foundation | **Not exited.** Only the substrate F2A needs: workspace, private databases, service authentication with tenant scopes, outbox, telemetry, containers. |
| 003 F1 manual markets | Not started. |
| 004 F2A financial kernel | **Kernel and reconciliation implemented and hardened for synthetic funds** (S24, S25, S28, S29). Not exited: see below. |
| Architecture correction | **Gate passed** on 2026-11-30 ([evidence](#architecture-correction-reconciliation)). |
| Foundation hardening | **Not closed.** Work done; finding [FH-1](#findings-register) needs an owner decision. Functional expansion stays paused. |
| 005 to 007 | Not started. |

**Order note.** F2A was started before F0 exit. It depends on F0 only for the substrate above, and
the roadmap asks for the financial kernel before placement. New money intents are refused by every
shipped artifact until S04 and S05 exist, so the open F0 protection work cannot be bypassed.

## What exists

| Path | Content |
|---|---|
| `common/java/common-domain` | Exact money ([ADR-006](../adr/ADR-006-money.md)), errors, scope, hashing and derived identities. |
| `common/java/common-application` | `UnitOfWork`, outbox, command and admission contracts. |
| `common/java/common-recovery-trust` | Canonical and signed statements, lift and reopening verification. |
| `infrastructure/{platform,dataaccess,outbox,recovery-admission}/java` | Workload authentication and scopes, correlation, error envelope, strict JSON; unit of work and command receipts; outbox; recovery fence. |
| `services/wallet` | S24: holds, captures, ledger-confirmed credits. No unheld debit and no balance setter. Modules: domain-core, domain-service, application, dataaccess, container. |
| `services/ledger` | S28: balanced append-only journals and linked reversal. Same modules as Wallet. |
| `services/transactions` | S25: persisted sagas, commit decision, leases, recovery, deny-by-default protection guard ([ADR-002](../adr/ADR-002-financial-coordination.md), [ADR-017](../adr/ADR-017-accounting.md)). Same modules as Wallet, plus integration. |
| `services/reconciliation` | S29: Wallet-to-Ledger drift detection, evidence, one-way wallet freeze ([card](../../services/reconciliation/README.md)). |
| `services/recovery-control` | Recovery control plane ([ADR-020](../adr/ADR-020-recovery-control-plane.md)): trust registry, checkpoint registration, incidents, signed lease, approvals, revocation and reopening. The four financial services lease from it and are fenced by it ([card](../../services/recovery-control/README.md)). |
| `tests/architecture` | Test-only module: the [architecture gate](../engineering/architecture-testing.md). |
| `tests/financial-e2e` | Test-only module: four services over HTTP, four databases, network fault proxy. |
| `compose.yaml`, `scripts/` | Local gates ([local quality](../engineering/local-quality.md)). |
| `deploy/` | Sandbox Compose, database provisioning, Prometheus, alerts, Tempo, Grafana dashboards. |

Money API (backend callers only, not yet published as OpenAPI): `POST /v1/money/deposits`,
`/reservations`, `/reservations/{id}/win|loss|payout-confirmation|cancellation`,
`/operations/{id}/reversal`, `GET /v1/money/operations/{id}`. `202` means pending and is not success.

## Pinned versions

Java 25 LTS, Spring Boot 4.1.3 (library versions from its BOM), Maven 3.9 image, PostgreSQL 18,
palantir-java-format 2.103.0, Checkstyle 14.4.0, SpotBugs plugin 4.10.5.0, Prometheus 3.16.0,
Tempo 3.1.1, Grafana 13.3.2, Trivy 0.76.2, Hadolint 2.14.0. Base and tool images are pinned by
digest in the Compose files, Dockerfiles and scripts, except `davidanson/markdownlint-cli2:v0.24.0`.

## Recovery of the interrupted run of 2026-11-29

An autonomous run was interrupted while it hardened the financial core. All of its changes were
uncommitted. Findings:

- **Uncertain operation:** an edit of `config/spotbugs-exclude.xml` chained to a full local gate.
  The edit was applied. The gate kept running after the interrupt and ended with exit 1: 107 of 108
  integration tests passed. The failing test expected the freeze to be permanent, which the new
  governed release replaces. The test database is on `tmpfs` and was removed; no container,
  volume data or Git lock was left behind.
- The dirty tree was saved to the local ref `refs/backup/interrupted-20261129` before any edit.
- **Committed baseline:** commit `2311109`, exported with LF line endings, passed with 32 unit and
  108 integration tests. A first export with CRLF failed the format gate, so `.gitattributes` now
  forces LF for every text file.

The hardening was then completed: tests for every new behaviour, and these corrections: a reserved
idempotency key prefix for expiry commands, a linear orphan lookup, complete history reads when no
page limit is sent, a retryable "limit not configured" failure, and per-reservation isolation of
expiry failures.

## Verification evidence

| Command | Result on 2026-11-29 |
|---|---|
| `sh scripts/check-local.sh` | exit 0: Markdown lint, gitleaks and Hadolint clean; Spotless, Checkstyle, SpotBugs and compiler warnings clean; 35 unit tests and 119 integration tests, 0 failures, 0 skipped |
| `sh scripts/check-images.sh` | exit 0: all smoke checks, per-database restore drill, SIGTERM drain, no fixable HIGH or CRITICAL Trivy finding, SBOMs |
| Deliberate defect (2026-11-28) | With retry command keys made unstable, `RecoveryIT` failed on the reconciliation invariant. The file was restored |

Covered by tests: golden casino and withdrawal flows; duplicate and altered payloads; 12-way
duplicate races; 30-way casino and withdrawal spending race; competing win, loss and cancel;
not-delivered and response-lost faults at 15 remote steps, each also with a Transactions restart
(restart by closing the application context, not by killing the process); blocked and stale-lease
paths; reversal including spent winnings; tenant, book, caller and database isolation; database
guards; a 150-step seeded model check.

### Restore drill

`scripts/restore-drill.sh`, run by the image gate, dumps each database, drops it, recreates it and
restores it. Row counts and content digests of every table matched, no runtime role could connect to
another database, `ledger_app` still had no `UPDATE`, the Ledger guard triggers existed, services
became ready and reconciliation passed over the restored wallet and journal.

**Procedure finding:** database `CONNECT` privileges are not in a single-database dump and must be
re-applied. **Limits:** Wallet and Ledger held rows; the Transactions money tables were empty
because the shipped artifact refuses intents. This is not point-in-time recovery, a consistent
cross-database backup, or an RPO or RTO claim.

## Independent review

An Opus security review of the first kernel version reported 2 High, 3 Medium, 1 Low-Medium and 2 Low
findings, all from static reading.

| # | Finding | Resolution |
|---|---|---|
| 1 High | Credentials not bound to tenant or book | Fixed: explicit scopes per credential; negative tests and smoke check |
| 2 High | Ledger commit validation could be bypassed by the runtime role | Fixed: per-line deferred validation, forced creation transaction id; tests |
| 3 Medium | Wallet and Transactions state rules not enforced by databases | Fixed: guard triggers; tests |
| 4 Medium | Limits evaluated before idempotent replay | Fixed; over-limit win stays held by design |
| 5 Medium | Hold refusal detected by denylist | Fixed: allowlist |
| 6 Low-Medium | Duplicate could be denied by the guard | Mitigated: re-check; narrow window documented in ADR-002 |
| 7 Low | Unexpected failures retried without backoff | Fixed: backoff, counter, oldest-pending alert; no automatic blocking |
| 8 Low | Unauthenticated management port; excess `wallet:open` | Permission removed. Port stays on an internal network (accepted sandbox limitation) |

The same reviewer then re-read the fixes. It confirmed 1, 2, 4, 5 and 7, accepted 8, and reported:

| # | Re-verification finding | Resolution |
|---|---|---|
| N1 Medium | Two updates of one wallet row in a transaction could be explained by one movement | Fixed: one change per wallet per transaction, including across savepoints; tests |
| N2 Medium | Guards covered updates only; rows could be inserted part way through a saga, and holds without funds | Fixed: insert guards; held balance must equal active holds; tests |
| N3 Low | Movements could exist without a balance change; the check lacked an index | Fixed: deferred requirement and index; tests |
| 6 Low | A retry can still be denied before the original commits | **Open.** Unreachable with the shipped guard. The real guard client must not ship before intent or decision is persisted per key ([ADR-002](../adr/ADR-002-financial-coordination.md)) |

N1 to N3 are verified by tests that run each attack; the third pass below re-read them. Every
review was static; none is gate G3.

A third pass reviewed S29. It found no way for a correct system to be reported discrepant, confirmed
N1 and N2 closed and N3 closed apart from R4, and reported:

| # | Finding | Resolution |
|---|---|---|
| R1 Medium | One reconciliation token reached three services and could freeze any wallet | Mitigated: one credential per destination, freeze separated from read. **Open:** the freeze credential holder can still freeze any wallet; Wallet cannot verify the run; no rate limit |
| R2 Medium | Blocked or stuck work let a run pass indefinitely | Fixed: any in-flight wallet makes the run `INCONCLUSIVE`; test with a blocked operation |
| R3 Low | Ledger player-cash lines matching no wallet or another currency are never examined | **Open** |
| R4 Low | Gap in N3: forcing constraints early admitted an unapplied movement | Fixed: movements and holds re-run the balance assertion (`V2`); test |

**The R1, R2 and R4 changes are verified by tests and have not had a further independent review.**

## Independent review of the hardening (2026-11-29)

A static Opus security and financial review of the completed hardening found no Critical or High
defect, and could not construct a case in which real drift is reported `PASSED`. It ran nothing.

| # | Finding | Resolution |
|---|---|---|
| M1 Medium | An older Reconciliation would read truncated pages and freeze correct wallets | Fixed: without a limit the read is complete; test |
| M2 Medium | A resume or release request cannot be rejected or withdrawn, so it occupies the only slot | **Open.** Fails closed; no shipped credential holds the permissions. Needs a rejection state before any grant |
| L1 | Each freeze voids a pending release, which widens the R1 residual | **Open**, part of R1 |
| L2 | The orphan account listing rescans the scope for every page | **Open.** A large scope ends `FAILED`, never `PASSED` |
| L3 | Both digests of a rotating credential share one expiry | **Open** |
| L4 | A missing limit configuration became a lasting verdict | Fixed: retryable. The stored guard message must stay free of personal data when the real guard ships |
| L5 | One unexpected error stopped the expiry batch | Fixed |
| L6 | The expiry clock starts before the hold is confirmed | **Open**, to be decided with the time-to-live (ADR-010) |
| L7 | The `V3` Wallet index blocks writes; old instances fail safely during a rolling upgrade | **Open.** Upgrade with money intents stopped |
| L8 | The management port is outside the transport policy | **Open** |

R3 (orphan Ledger lines) and finding 6 (retry denied before the original commits) are closed. R1
stays mitigated: the freeze credential is now bound to explicit scopes and a freeze can be
released, but Wallet still cannot verify the cited run and there is no rate limit.

## Known defects and limitations

- R1 residual and the open findings M2, L1 to L3 and L6 to L8 above.
- A reconciliation run is synchronous and reads every wallet and every movement; it does not scale
  and needs checkpoints. On a busy scope it will often be `INCONCLUSIVE`. No scheduler.
- Static sandbox bearer tokens over plain HTTP in the sandbox. Without an explicit sandbox switch a
  service refuses to start without TLS. No TLS deployment has been exercised. No revocation (S02).
- No reservation expires in any shipped configuration, because no time-to-live is approved.
- `money:reverse` and the release and resume permissions are granted to nobody.
- A win above the technical maximum cannot be settled until payout caps are decided.
- The Wallet does not verify `journalId` with the Ledger; only an S29 run detects a false one.
- Outbox rows are not published or purged. No broker, inbox or consumer exists.
- The free-text reversal reason is stored in Transactions and could contain personal data.
- Maven has strict checksums but no lockfile or signature verification.
- A shared sandbox PostgreSQL cluster is a shared failure domain.
- Restore with unfinished operations is verified only for dumps of one instant
  ([FH-1](#findings-register)). Abrupt process termination is verified for the processes of the
  services, not for a failure of the database server or the host.

## Pending work

F2A exit: S26 cashier with synthetic provider (S27 stub) and fee contract; transaction ticker projection (needs S32, S33, WebSocket gateway); published OpenAPI with a
compatibility gate; operation history queries; cross-database restore policy; load and recovery measurements; finance review (gate G3).

F0: S01 tenancy and policy; S02 identity (local, Google OIDC with PKCE, MFA, sessions, machine
credential lifecycle); S03 player account; S04 and S05 with deny defaults, then a real
`ProtectionGuard` client; S06, S07; S31, S32 audit and health; API Gateway; WebSocket gateway;
central logs (Loki-compatible); restore coverage for each new database.

- The database guards stop mistakes and simple tampering by a runtime role. A compromised runtime
  role can still write internally consistent rows that reference a journal that does not exist;
  only a reconciliation run detects that.

## Decisions needed from the owner

None of these block the next tasks; each blocks the feature named.

| Decision | Blocks |
|---|---|
| Payoff rounding mode and stake increments (ADR-004, 006) | quote, acceptance and settlement (F2B) |
| Initial house rules; source 01 is not in the repository | F2B rule pack, F4 |
| Resettlement after funds are spent (ADR-007) | negative-balance or debt handling |
| Payout caps and approved limits (ADR-005) | real limits; over-limit wins |
| Chart of accounts approval and pending-wager account (ADR-017) | sportsbook capture at acceptance, G3 |
| Reservation expiry, thresholds and SLOs (ADR-010) | expiry, approved alerting |
| Idempotency and receipt retention (ADR-011) | any purging; see ADR-002 warning |
| Google OAuth client for a non-production project | live OIDC verification (a stub issuer can test the protocol) |

## Next action

The architecture correction is complete:

1. Done: [ADR-018](../adr/ADR-018-architecture-patterns.md), the engineering standards, the skills
   and the profile on all 35 service cards.
2. Done: the [ArchUnit gate](../engineering/architecture-testing.md) with controlled violations, and
   characterization tests of the persisted and published formats, captured before any refactor.
3. Done: Wallet, Ledger, Transactions and Reconciliation, each with the full gates, static Opus
   review and its own commit. The migration exemption list is deleted, so every service is under
   every layer rule.

The final foundation hardening is described [below](#final-foundation-hardening). Functional
expansion resumes only when the owner closes that phase.

After it: published OpenAPI with a compatibility gate, the open findings of the register in their
proposed phases, then S26 and S27, then F0.

## Architecture correction: Wallet

### Recovery of the second interruption (2026-11-29)

The session that refactored the Wallet passed both gates after its last edit and then hit a usage
limit before its independent review ran. A later session on another model provider applied an
incomplete Ledger refactor: 13 files that did not compile. Before any edit, the whole dirty tree was
saved to the local ref `refs/backup/recovery-20261129b`, and the Ledger work was parked in a Git
stash so that the Wallet was validated and committed alone. No gate or review result of that later
session was found.

### Independent review

Two static Opus reviews ran: money and security equivalence against commit `1c2f5d4`, and ADR-018
conformance. Neither ran any code. The first found no Critical, High or Medium regression in
transactions, locking, money, idempotency hashes, receipts, outbox facts, permissions or the HTTP
surface.

| Finding | Resolution |
|---|---|
| The composition-root rule enforced less than documented | Fixed: technical ports, shared mechanisms, network types, messaging and method references; controlled violations |
| Types nested in a technical port passed the domain rule | Fixed; controlled violation |
| Three rule narrowings were not recorded | Fixed in [architecture testing](../engineering/architecture-testing.md) |
| A port could also be implemented in `config` | Fixed; controlled violation |
| The new fixture showed that the port rule compared classes across two imports, so port fixtures could fail for the wrong reason (production runs were not affected) | Fixed: compared by name |
| The aggregate accepted any hold | Fixed: a hold carries its wallet and the aggregate refuses a foreign one; test |
| Hold end and release approval were unconditional writes | Fixed: conditional with a row count check |
| The dangerous-grant startup rule could be skipped under lazy initialization | Fixed: always eager |

The architecture reviewer then re-read the fixes and confirmed the three required ones closed. Its
two new findings (method references; messaging banned from inbound adapters) were then fixed and are
verified by the gate only.

**Open, none changes behavior today:**

- Permission checks are split between controllers and use cases, as before the refactor.
- Several statements rely on the preceding scoped lock and carry no tenant or book predicate, as
  before.
- An audit without a page limit is unbounded, as before.
- Release maker-checker compares credential names, not people.
- A version-check failure would answer `500`; it is unreachable while every write follows a lock.
- Reads now enforce domain invariants, so the matching database constraints are load-bearing.
- The event port takes a state and a fact separately; `WalletRepository` has two `save` overloads.
- The composition-root rule does not see work done through the service's own ports or use cases,
  `java.nio` channels, or a technical port implemented in `config`.
- Inbound adapters have no rule against publishing to a broker. Add one with the first broker.
- The Rich and Moderate profiles are checked by the same rules.
- ADR-018 section 1 still allows the whole shared core in `domain`; the rule is stricter.

### Evidence

| Command | Result on 2026-11-29 |
|---|---|
| `sh scripts/check-local.sh` | exit 0: 49 unit, 62 architecture and 130 integration tests, 0 failures, 0 skipped |
| `sh scripts/check-images.sh` | exit 0: smoke checks, per-database restore drill, SIGTERM drain, no fixable HIGH or CRITICAL finding, SBOMs |

## Architecture correction: Ledger

The incomplete Ledger refactor found at recovery was not patched. An Opus analysis found that it
could not compile or start, that every journal read and post would fail in a value constructor, and
that it changed the JSON type of the journal `currency`. It was rebuilt from that analysis. The
original stays in the local ref `refs/backup/recovery-20261129b`.

Four characterization tests (journal response values, reversal error order, replay and conflict,
position field sets and limits) were added first and passed against the committed Ledger.

The local gate then found two defects in the new design: SpotBugs `EI_EXPOSE_REP2` on the repository
port (one exact-type exclusion, as for the Wallet) and a package cycle between the application and a
read port (the port now returns domain types).

A static Opus financial and security review, which ran nothing, found no Critical, High or Medium
regression and nothing that had to change before commit.

**Open, from that review, none a change of behavior:**

- The request body binds to the domain record `PostingInstruction`; the contract tests guard its
  field names.
- The event publisher takes the journal and the event, and uses only the type of the event.
- `PlayerCashMovement` and `PlayerCashReference` are read values without invariants in `domain`.
- `JournalEntry` and `Journal.stored` do not validate; the database guards still apply at commit.
- No test replays a reversal, races two posts, or pins a literal hash written by the old code.
- As before: the running balance can overflow depending on line order; a position beyond the `long`
  range answers `500`; an unpaged journal history is unbounded; the line query relies on the scoped
  header query; permissions are checked in the controller.

| Command | Result on 2026-11-29 |
|---|---|
| `sh scripts/check-local.sh` | exit 0: 66 unit, 70 architecture and 134 integration tests, 0 failures, 0 skipped |
| `sh scripts/check-images.sh` | exit 0: smoke checks, per-database restore drill, SIGTERM drain, no fixable HIGH or CRITICAL finding, SBOMs |

## Architecture correction: Transactions

Eleven characterization tests were added first and passed against the committed service: the shipped
guard refusing new intents while obligations settle, validation precedence, stored verdicts, the
retryable pending decision, step receipts, journal line order, reversal commands for every net
direction, rejected and resumed facts, counter tags, expiry identity and unsafe startup
configuration.

The saga decisions are now domain code. The guard port returns a typed verdict, and the HTTP step
adapter refuses to run inside a database transaction. The recovery and guard tests follow the moved
types.

Two static Opus reviews ran nothing. The money and settlement review found no difference in any
amount, direction, journal line, bound or request hash. The saga and security review found nothing
that had to be fixed and one new Medium hazard: the typed verdict admitted an intent on a missing
answer. It could not happen with the shipped guard. It is fixed: only an explicit permission
admits, with a test that failed before the fix.

**Open, from those reviews:**

- The reconciliation permission of the in-flight query is checked only in the controller, as before.
- The finished-operations counter is incremented before commit, as before.
- A stored denial whose HTTP status no error kind stands for now fails the replay with `500`. No
  release has stored such a status.
- `AmountBounds` relies on the configuration binding to validate its maximums.
- **For the owner:** ADR-018 records the commit decision point as the multi-aggregate transaction.
  Settlement also ends the operation, its reservation and its outbox fact in one transaction, as it
  did before. The accepted ADR has not been edited.

| Command | Result on 2026-11-29 |
|---|---|
| `sh scripts/check-local.sh` | exit 0: 74 unit, 78 architecture and 145 integration tests, 0 failures, 0 skipped |
| `sh scripts/check-images.sh` | exit 0: smoke checks, per-database restore drill, SIGTERM drain, no fixable HIGH or CRITICAL finding, SBOMs |

## Architecture correction: Reconciliation

Six characterization tests were added first and passed against the committed service: a failed
freeze, a second run over a frozen wallet, run visibility by scope, listing validation order, stored
totals, evidence, facts and metrics, and the inconclusive facts.

The run verdict, orphan matching and wallet readings are now domain code. The sources are four ports
of one HTTP adapter, which refuses to run inside a database transaction. New unit tests cover the
rules against a wrong freeze or a false pass, including orphan matching in another currency, which
no test covered before. With the last service refactored, the architecture migration ratchet and
the transitional `ApiException` are deleted, and two unused SpotBugs exclusions are removed.

A static Opus security review, which ran nothing, found no Critical, High or Medium regression and
nothing that had to change before commit. Its orphan test gap is closed.

**Open:** no test calls a source inside a transaction to prove the adapter refuses it. As before:
the freeze sends no correlation header; confirmed wallets already being checked may still be frozen
after a run fails; a failed finish leaves a `RUNNING` row; a failed mark leaves evidence of a frozen
wallet that says it was not frozen; no startup rule requires the four source tokens to differ.

| Command | Result on 2026-11-30 |
|---|---|
| `sh scripts/check-local.sh` | exit 0: 81 unit, 86 architecture and 151 integration tests, 0 failures, 0 skipped |
| `sh scripts/check-images.sh` | exit 0: smoke checks, per-database restore drill, SIGTERM drain, no fixable HIGH or CRITICAL finding, SBOMs. Run before the last test-only addition |

Every review of the correction was static; none is gate G3.

## Final foundation hardening

Authorized by the owner on 2026-11-30. No production behavior changed. G3 financial sign-off is
**pending**: every review named here is a static AI review and is not a financial approval.

### What was proven

| Area | Evidence (synthetic data, disposable databases) |
|---|---|
| Abrupt termination | `AbruptTerminationIT`: the saga owner runs as its own process and ends by SIGKILL, with no shutdown hook. All 17 remote steps, each before delivery and after the owner committed (34 interrupted operations in one kill); five points inside local transactions (intake, result recording, rejection, reservation and outbox statements of settlement); the Wallet and the Ledger inside their own transactions |
| Recovery results | One effect per operation: one terminal fact, at most one journal, no repeated movement, balances equal to the Ledger, the same key replaying the same operation. Interrupted work reconciles `INCONCLUSIVE` with no finding or freeze, and `PASSED` once complete. A blocked operation survives and resumes only by request and approval. A reservation with an unknown hold admits no decision |
| Duplicate delivery | `RecoveryIT`: every remote step delivered twice, with identical owner answers and one effect. Lost and undelivered commands now include deposit verification and the net-zero reversal |
| Restore | `RestoreWithUnfinishedOperationsIT`: three databases dumped at one instant with pending, uncertain and blocked operations; tables, sequences and role isolation identical; each completes once; keys, denials and an unapproved resume request survive |
| Transaction boundary | `TransactionBoundaryIT`: with a real transaction manager, all 7 saga commands and 7 reconciliation calls are refused before any request is sent, and send exactly one outside a transaction. An architecture rule requires the check of every adapter that calls another system. Only the two HTTP adapters call out |
| Wallet | Final independent review of the committed code: no Critical or High. `WalletOwnershipIT` covers foreign capture and release, a reused hold identifier and a freeze racing an approval |
| Architecture gate | Independent audit; its three High bypasses are closed, each with a controlled violation |

**Limits.** The outbox has no publisher, broker or consumer, so redelivery, consumer deduplication
and ordering cannot be tested; only atomicity with the state change, one fact per outcome, and
survival of restore are. The lease expiry after a kill is simulated by moving the expiry time. Restore
proves nothing about dumps of different instants, point-in-time recovery, RPO or RTO.

### Findings register

Severity is the engineering severity. "Blocks" means: blocks closing this phase.

| ID | Finding | Severity | Financial impact | Architectural impact | Blocks | Plan |
|---|---|---|---|---|---|---|
| FH-1 | **(Partly fixed, ADR-019 M1: the reproduced same-key retry no longer moves money. Competing decisions, effects nobody retries and undeclared restores remain open.)** **Restoring Transactions behind Wallet and Ledger lets a retried key move money twice, and reconciliation passes.** Idempotency records exist only in Transactions, and the owners deduplicate by operation identifier, which is new. Reproduced on 2026-11-30: a deposit of 25.00 retried after such a restore left 150.00 instead of 125.00; Wallet and Ledger agreed and the run passed. The behavior predates the refactor | High | Duplicate money movement after a partial or skewed restore | No cross-database recovery rule exists | **Owner decision** | Needs an approved recovery policy (restore order and intake closure, or an owner-side cross-check). Nothing was invented |
| FH-2 | Restoring the Wallet behind Transactions loses holds that reconciliation does not compare with reservations; the stake becomes spendable and the run passes. From code analysis, not reproduced | Medium | Stake spendable twice after a skewed restore | Reconciliation scope | With FH-1 | Same policy; reservation-to-hold check in S29 |
| R1 | The freeze credential can freeze any wallet; the Wallet cannot verify the cited run; no rate limit | Medium | Denial of new holds | Trust between services | No | Before any non-sandbox credential (S02, S32) |
| W-M1 | A lost reply to a release request leaves its identifier unreadable, so the freeze cannot be released without a new freeze | Medium | Funds stay held longer | API change needed | No | Before the release permissions are granted to anyone |
| M2 | A resume or release request cannot be rejected or withdrawn | Medium | None (fails closed) | Workflow gap | No | With W-M1 |
| FH-3 | A replayed fact after restore has a new event identifier | Medium | None today | A future consumer must deduplicate on aggregate and version | No | With the first publisher (ADR-015) |
| AG-1 | Gate gaps: inbound adapters and the domain use deny lists (no rule for broker publication, clock or random sources, threads, processes); Rich and Moderate profiles run the same rules; a missing `config` package passes; negative tests match by substring; technical ports in `config` and a throwable adapter class are not constrained | Medium | None today | A future violation could pass | No | With the first broker consumer and the next new service |
| FH-4 | The protection guard has no transaction-boundary check; it is local today | Low | None today | Remote guard must add one | No | With the S04 and S05 client |
| FH-5 | A kill between freeze and mark leaves evidence that says not frozen; a killed or failed run stays `RUNNING` | Low | Misleading evidence | None | No | S29 resolution workflow |
| FH-6 | An unreadable Ledger journal identifier is handled as a failed attempt, not an unknown outcome; a boundary refusal retries silently. Both fail safe | Low | None | Observability | No | S25 alerting (ADR-010) |
| FH-7 | The lease rule ignores connect, lock and statement timeouts; overlap stays safe through idempotency and fencing | Low | None | None | No | With approved SLOs |
| W-low | Wallet invariant breaches answer retryable `500`; some writes rely on the preceding scoped lock; hold and journal identifiers are unique across tenants; maker-checker compares credential names; free-text reasons are kept; unpaged audit is unbounded | Low | None found | Defence in depth | No | S24 hardening with S02 and ADR-011 |
| L1-L3, L6-L8 | Open items of the earlier hardening review above | Low | None found | Operations | No | As recorded above |
| Services | The open items listed per service in the sections above (permission checks in controllers, counters before commit, source token distinctness, and others) | Low | None found | Consistency | No | With the next change of each service |

No Critical finding is open. FH-1 is the only open High finding.

## Tooling notes

- In Git Bash, set `MSYS_NO_PATHCONV=1` when passing container paths to `docker`.
- `jqwik` is not used; property tests are seeded JUnit tests.
- Refresh the graph with `sh scripts/graphify.sh update` after structural changes (docs/engineering/knowledge-graph.md).

### Commit 11: reassertion, quarantine, legacy (2026-12-03, synthetic data)

Fixed from the fence review: L4 (the database admits `REASSERT` only when the lease is in the
reassertion phase; `WalletRestoreIT` shows a write refused while restoring), M2 (`RECORD` cannot insert an
operation or a reservation, `FREEZE` cannot insert a wallet; `RecoveryFenceIT`), L5 (effects are sent only
while the lease permits that kind of work). The integration tests drive the real services through an
incident against the stand-in control plane: Wallet and Ledger restores rolled forward and passing
the recovery run, Transactions with the Wallet or the Ledger restored to another instant (found, quarantined,
completed once), an interrupted reassertion resumed after a restart, and legacy and mixed records
escalated and never rewritten. The reassertion cannot tell newly applied effects from held ones, and
reasserts only the steps that have a receipt.

### Commit 12: scripts, drill, runbook, metrics (2026-12-03, synthetic data)

`sh scripts/check-images.sh` passed (exit 0) with the drill wired in: coordinated backup in the fixed order,
a non-canonical manifest refused, the registering credential refused as verifier, registration and verification
with the real control plane (checkpoint 1), a repeated registration changing nothing, a restore refused while
the deployment is open, and a restore of the Transactions database identical to the manifest. The fence metrics,
the four alerts and the dashboard panel were found in Prometheus and Grafana. The first two runs found two
mistakes of the drill itself (it ran after smoke checks that write to the owners without Transactions, which a
backup rightly refuses, and a "tampered" manifest in the canonical encoding is simply another set). The drill
backs up a deployment with no operations, because the shipped Transactions artifact accepts no intent: it proves
the procedure, not the content of a busy set. No recovery with approvals was run by a script; no tool signs.

### Fourth review of commits 9ee8938 to 5f588d2 (2026-12-04, synthetic data)

A final independent review found no Critical and no High finding remaining, and the items below. They were fixed in
two commits ordered by risk: 20 (N2, H2-a, N1, H2-b, H2-c, M6 gap, with their tests) and 21 (T1, the documents).

| Finding | Fix | Test |
|---|---|---|
| N2 a run with a discrepant wallet and an unexamined one was `DISCREPANCIES` and could read as resolved | `RunTotals.recoveryStatus()`: a recovery run with any inconclusive, in-flight or uncertain wallet is `INCONCLUSIVE`, whatever else it found. A routine run keeps `status()`, which still reports the discrepancy beside unfinished work. The findings of an inconclusive run stay recorded and their wallets frozen, but cannot be quarantined | `RunTotalsTest`, `RecoveryRunServiceTest.aDiscrepantWalletBesideAnUnexaminedOne...`, `EvidenceSetTest.aRunThatLeftAWalletUnexamined...`, `IncidentLifecycleIT.aRunThatLeftAWalletUnexamined...` |
| H2-a the control plane kept a quarantine in `AWAITING_AUTHORIZATION` that Transactions never applied | A quarantine is accepted only in `RECONCILING`. Transactions states `quarantine-applied/1` (finding, proposal) after it applied (or already held) the quarantine, and `requireEligible` needs it for every kept quarantine, whichever run it belongs to | `EvidenceSetTest` (kept but not applied blocks; phases), `IncidentLifecycleIT.aKeptQuarantineThatIsNotStatedAsApplied...`, `...aQuarantineStatedWhileTheIncidentAwaitsAuthorizationIsRefused...`, `QuarantineServiceTest` |
| N1 a rejected operation for a wallet that never existed made the incident unreopenable | `walletsWithOperations` lists a wallet only with an operation that is not `REJECTED` or that has a step receipt | `RecoveryEvidenceIT.aDepositRejectedBeforeItReachedAnOwner...`; `aWalletThatOnlyTransactionsStillRecordsIsNeverPassedOver` still reports |
| H2-b a quarantine could name a finding of an old, failed or inconclusive run | Only a finding of the newest run of its scope with discrepancies (`QUARANTINE_NOT_CURRENT`) | `EvidenceSetTest`, `IncidentLifecycleIT` |
| H2-c two kept quarantines for one subject with different expected operation or intent | `QUARANTINE_CONFLICT` | `EvidenceSetTest`, `IncidentLifecycleIT` |
| M6 gap the quarantine endpoint did no tenant or book check | The request names `tenantId` and `bookId`; the credential must cover them (403), and the statement (now `quarantine/2`) carries the scope, which must be that of the run that named the finding | `RestoreUnderFenceIT.aQuarantineOfAScopeThatTheCredentialDoesNotCover...`, `EvidenceSetTest` |
| Outage reported as refusal | A 5xx answer of the control plane is `UNAVAILABLE_<code>` (retryable) in Transactions and Reconciliation; only its own refusal is a conflict | `QuarantineServiceTest` |
| T1 H2 was shown only against the stand-in | `RealQuarantineEvidenceIT` wires the real control plane (keys generated at run time) with the real Transactions and Reconciliation: a forgotten deposit, a recovery run with findings, a mismatched quarantine refused (`QUARANTINE_MISMATCH`, also for another scope, and `QUARANTINE_NOT_KEPT` at Transactions), the proposal kept, applied and stated as applied, and the incident frozen for authorization. It declares that nothing was restored although Transactions was restored, which the control plane does not check; it proves nothing about restores. Earlier statements about H2 rested on `EvidenceSetTest` and `IncidentLifecycleIT` (real control plane, simulated services) and on stand-in ITs, which are not evidence against the real control plane | `RealQuarantineEvidenceIT` |

Proof that the new defences can fail: `RunTotals.recoveryStatus()` returning `status()`, `Quarantine.acceptedIn` accepting
`AWAITING_AUTHORIZATION`, and the applied check disabled were run once with the new tests. `RunTotalsTest`,
`RecoveryRunServiceTest.aDiscrepantWalletBesideAnUnexaminedOne...`, two `EvidenceSetTest` tests and two
`IncidentLifecycleIT` tests failed. The files were restored and `diff` showed them identical to the working copy before.

Known limits (severity in [the runbook](../operations/disaster-recovery.md#known-limits); N3 and N4 as of this review, see
[S-N4](#s-n4-bounded-evidence-and-a-declared-scope-list-n4-resolved-n3-part-1-synthetic-data) for their present state): N3
scope coverage is not enforced (Medium); N4 evidence submission parses every kept statement again, so many large runs can
exhaust the heap of the control plane (Medium, fails closed); N5 earlier `/1` statements changed their fields without a bump (Low, sandbox only); no governed
quarantine lift (Medium for a draft pull request, High and a release blocker before real funds; a governed lift was built later, see [S-LIFT](#s-lift-governed-quarantine-lift-adr-021-2026-12-09-synthetic-data)); the advisory lock caveats.
The operator supplies unchecked choices: which scopes are run, which databases the restore script replaces, the free
disposition of an escalation review. Repair of an interrupted quarantine is by calling again: nothing forces or detects an
uncalled repetition.

Gate of commit 20 (`fc0c9e3`, observed): unit tests money 18, platform 81, wallet 15, ledger 19, transactions 32,
reconciliation 73, recovery-control 57, architecture 120; integration tests recovery-control 85 and financial-e2e 309;
no failure. The gate of commit 21 adds `RealQuarantineEvidenceIT` and is reported with the image gate in the hand-off,
because recording it here would need a further gate.

### Last independent review of `fc0c9e3` and `94de4b0` (static, read only, not a financial approval)

No Critical or High finding in what was read. Closed in the next commit: M1, the evidence adapters of Transactions and
Reconciliation read any answer that was not a 4xx or 5xx as kept; they now require status 200 and a receipt whose digest is
the SHA-256 of the statement that was sent (`HttpRecoveryEvidenceTest`). Open, none blocking a draft pull request:

| Finding | Severity | State |
|---|---|---|
| M2 in the sandbox the bootstrap holds the evidence credentials of Transactions and Reconciliation and both authority keys, so the "quarantine applied" statement is an assertion of Transactions that the control plane cannot verify | Medium for a release, Low for a draft | Partly closed (S-M2, see below). Separated: the keys and the credentials among the steps of the bootstrap, and the keys from the control plane. Not closed: the evidence is still stated by a stand-in that holds the two evidence credentials. Production custody must give only the Transactions workload its token; optionally sign the statement with a workload key |
| L1 the control plane cannot check N2 itself: the counters are only inside the run digest and there is no database check for a recovery run that is `DISCREPANCIES` beside unexamined wallets; `run/1` kept its version | Low | Closed (S-RUN2). `ebenyra-recovery-run/2` carries the counters; the parser and CHECK constraints of migration V6 refuse the impossible combinations; a kept `run/1` is a legacy run that never counts. The checks bind the summary columns, not the statement body |
| L2 the N1 wording overclaims: a first-step refusal by an owner also leaves a rejected operation without a receipt, so a wallet is hidden only if the Wallet forgot it, the Ledger has no account for it and every operation for it is rejected without a receipt | Low | Open. Wording corrected in the runbook; optionally list every operation that dispatched a step |
| L3 "newest" run means newest by arrival and recovery runs of one scope are not serialized | Low | Closed (S-RUN2). Tickets per incident and scope, newest means highest run sequence, `RUN_SUPERSEDED` otherwise; Reconciliation allows one `RUNNING` recovery run per incident and scope. Residual: a run that a crash leaves `RUNNING` blocks the next one of its scope until an operator ends it (fail closed, documented) |
| L4 a finding id in the newest runs of two scopes may refuse a valid quarantine; a transient 4xx from a proxy (408, 429, 401) is a non-retryable refusal | Low | Closed (S-RUN2) for the finding id (`incident_finding`, `FINDING_ID_REUSED`). The proxy half had been closed earlier: only a 4xx problem document with a code is a refusal (`HttpRecoveryEvidenceTest.onlyACodedProblemDocumentIsARefusal`). Legacy runs (before V6) are not entered into `incident_finding` |

### S-RUN2 run/2, run tickets and finding identifiers (L1, L3, L4; synthetic data)

What changed:

- `ebenyra-recovery-run/2` (control plane: `SubmittedEvidence`, `EvidenceItem.Run`, `EvidenceSet`; Reconciliation:
  `RecoveryRunEvidence`) states `run-sequence`, the counters `consistent`, `in-flight`, `uncertain`, `inconclusive`,
  `discrepant`, `orphans` and `finding-count`, then the findings. `PASSED` needs every counter but `consistent` to be 0;
  `DISCREPANCIES` needs `in-flight`, `uncertain` and `inconclusive` to be 0 and `discrepant + orphans > 0`; the finding
  count must equal the number of findings. A submitted `run/1` is refused (`INVALID_EVIDENCE`). A stored `run/1` is read
  as a legacy run (`SubmittedEvidence.parseStored`): it never counts (`requireEligible` reports
  `EVIDENCE_INCOMPLETE`, a quarantine of its finding is `QUARANTINE_NOT_CURRENT`) and the incident stays readable.
- Control plane migration V6: summary columns and CHECK constraints on `incident_evidence` (backfill by body prefix, legacy
  rows NULL), table `run_ticket`, table `incident_finding`, and triggers that keep a run only under the highest ticket of
  its scope, keep tickets gapless, and keep a finding identifier in one scope. The CHECK constraints bind the columns, not
  the body.
- `POST /v1/recovery-control/incidents/{id}/runs` (Reconciliation credential) issues the ticket under the head lock and
  logs it (`RUN_TICKET`). A run statement is kept only if its sequence is the highest ticket of its scope
  (`RUN_SUPERSEDED`, 409); a finding identifier already stated in another scope is `FINDING_ID_REUSED` (409). "Newest"
  is the highest sequence, never arrival.
- Reconciliation migration V10: one `RUNNING` recovery run per incident, tenant and book (partial unique index,
  `RECOVERY_RUN_IN_PROGRESS`). A run asks for its ticket after it starts and before it reads; without a ticket it is
  `FAILED`, states nothing and `evidenceReceipt` is `NO_TICKET`.
- The stand-in evidence step of `RecoveryBootstrap.java` asks for a ticket and states a `run/2`; the stand-in control plane
  of the integration tests numbers tickets; all fixtures state `run/2` (`EvidenceFixtures`, `RecoveryDriver.run`).

Observed (container gate, synthetic data, 2026-12-08):

`docker compose run --rm test` (format check, Checkstyle, SpotBugs, unit, integration, ArchUnit, end to end) ended
`BUILD SUCCESS` in 10 minutes 11 seconds on fresh PostgreSQL clusters. Unit tests: money 18, platform 81, wallet 15, ledger
19, transactions 36, reconciliation 83, recovery-control 65. Integration tests: recovery-control 97, architecture 120,
financial-e2e 312. No failure in the final run. The first full run of the same tree, before the documents were finished,
had one error, `FenceRaceIT.stepOutcomeRecordedWhileFenced` ("No valid recovery lease is held", a lease timing race in a
test that touches none of the changed code); the identical tree passed in the next full run, and the test was not
investigated further. The Markdown lint (`docker compose run --rm lint`) found 0 issues. Earlier partial runs of this
slice failed on two tests of my own (`ControlDatabaseIT` expecting a constraint name that PostgreSQL does not report first,
and a Flyway target `999` in `LegacyRunMigrationIT`), fixed before the final run.

Proof that the new defences can fail: each of the following was disabled once, with the new tests, and restored
(`mutate` script in the scratch area, each pattern restored by the reverse replacement and the build green again afterwards).
Control plane, one run with `SubmittedEvidenceTest`, `EvidenceSetTest`, `IncidentLifecycleIT`, `ControlDatabaseIT` and
`LegacyRunMigrationIT` selected: the counter rules of `EvidenceItem.Run` (`SubmittedEvidenceTest.aPassedRunCountsNothing...`,
`aRunWithDiscrepanciesLeft...` failed), the refusal of a submitted `run/1` (`aSubmittedRunOfVersionOne...` failed), the newest
run by sequence (`EvidenceSetTest.theNewestRunIsTheOneWithTheHighestSequence...` failed), the legacy exclusion
(`aLegacyRunThatWasKeptEarlier...` failed), the ticket check of `EvidenceService` (`IncidentLifecycleIT.aRunThatDoesNotHold...`,
`anOlderRunThatArrivesLast...`, `ticketsAndSubmissionsThatRace...` failed), the finding check of `EvidenceService`
(`IncidentLifecycleIT.aFindingIdentifierNamesOneFinding...` failed), the three database CHECK constraints
(`ControlDatabaseIT.aRunSummaryThatContradictsItsStatus...` failed) and the four triggers (`ControlDatabaseIT.aRunIsKeptOnly...`,
`ticketsOfAScopeAreGapless...`, `aFindingIdentifierBelongsToOneScope...` and `LegacyRunMigrationIT` failed). The app guards
and the triggers were disabled in the same run, so each failure shows that its group has a test that fails without it, not
that each guard alone suffices. Reconciliation: the status-versus-counters check of `RecoveryRunEvidence`
(`RecoveryRunEvidenceTest.aStatusThatItsCountersContradict...` failed), the no-ticket branch of `ReconciliationService`
(`RecoveryRunServiceTest.aRunThatCouldNotGetATicket...` and `RecoveryEvidenceIT.aRunThatCannotGetATicket...` failed), the
ticket judgement of `HttpRecoveryEvidence` (`HttpRecoveryEvidenceTest.onlyATicketOfThisIncidentAndThisScope...` failed) and
the unique index of migration V10 (`RecoveryEvidenceIT.onlyOneRecoveryRunOfAnIncidentAndScopeCanBeRunning` failed).

Not covered: the real Reconciliation against a stale `RUNNING` row left by a crash (documented, no sweep); the
migration V10 on a database that holds two `RUNNING` recovery runs of one scope (it fails by design, not tested);
`incident_finding` is not backfilled from legacy runs; the image gate (`scripts/check-images.sh`, the bootstrap
`stand-in-evidence run` step against the real control plane image) was not run in this slice, only compiled.

### S-M2 sandbox credential least privilege (what is and is not separated)

Separated, in the sandbox only:

- The keys are generated into separate directories: `state/` (the state signing key, the only directory the control plane
  mounts, read only), `roots/technical`, `roots/financial`, `authorities/technical`, `authorities/financial` (mode 0700
  directories and 0600 files, on a host that has owners), `public/` (public keys and `recovery.env`) and `work/`
  (statements and signatures passed between steps). The control plane container can no longer read a root or an
  authority key, so it cannot sign a trust document or an approval.
- `scripts/recovery-bootstrap/RecoveryBootstrap.java` is a set of narrow steps (`sign-trust`, `submit-trust`, `initiate`,
  `declare`, `advance`, `binding`, `sign-approval`, `submit-approvals`, `reopen`, `stand-in-evidence`). Each loads only
  the one key or the one credential it needs. `scripts/check-images.sh` runs every step after generation in a container
  of its own that mounts only that key, so after generation no invocation holds both roots, both authorities, or a root
  and an authority. The `keys` generation step is the exception: it mounts the whole recovery directory and holds all four
  private keys in one JVM while it writes them.
  `open` runs the same steps as separate processes for the end-to-end tests.
- `scripts/check-images.sh` checks that the control plane container holds no key file other than the state key, mounts
  nothing else, and that each denied path (the root and authority directories, their key files, `/out` and `/artifacts`)
  is not readable inside that container (`test -r`; the check was proven able to fail by temporarily mounting a
  directory at `/artifacts`), and that the evidence credentials of Transactions and Reconciliation
  appear in the bootstrap only inside the stand-in markers.

Not separated, and not claimed:

- The evidence of Transactions (the reassertion pass) and of Reconciliation (a passed run) is still stated by the
  `stand-in-evidence` step with their two credentials, and the control plane cannot tell it from the services. The
  Reconciliation stand-in states an `ebenyra-recovery-run/2` statement under a run ticket that it asks for first, as the
  real service does (the `run/1` statement is legacy and is no longer kept). The real endpoints do not replace it in the
  sandbox bootstrap: no shipped sandbox credential holds the Transactions permission to start a restore reassertion, and
  the real run is exercised by the end-to-end drill (`tests/financial-e2e`), not by the bootstrap. The stand-in is
  documented as a stand-in in the program and in the disaster-recovery runbook.
- One person who runs the sandbox owns every key file and every synthetic credential, and can read them all. This is
  separation between the steps and from the control plane, not custody and not two persons.
- Production custody (KMS or HSM, a signer per authority, workload credentials held by the workloads) is not built.
  The keys remain generated at run time and are never committed.

### S-N4 bounded evidence and a declared scope list (N4 resolved, N3 part 1; synthetic data)

Scope of this slice: known limit N4 (a submission parsed every kept statement again) and the buildable half of N3
(ADR-022, option 1). **N3 is not closed**: the operator still chooses the scope list, no authoritative source of the
scopes exists, and ADR-022 is proposed, not approved (its option 2, the expected scopes in the backup manifest, is not
built and was not touched).

What changed (control plane only):

- Migration V7 adds a summary to each row of `incident_evidence` (`item_type`, `body_bytes`, `statement_epoch` and the
  columns that each kind of statement is decided by), the table `run_finding` (the findings of every run, one row each, with
  a deferred check that a run has all the findings that it states), the table `evidence_limit_breach`, and a backfill of
  every row kept so far from its statement (tested on rows of V5 and V6: `LegacyRunMigrationIT`). The CHECK constraints
  bind the columns to each other and `body_bytes` to the real size of the body, not the columns to the body.
- `EvidenceService.submit` parses only the submitted statement. It reads what is kept through the port `IncidentEvidence`:
  `keptDigest` (one row by key), `relevantTo` (only what the submission is compared with: the escalation that a review
  names, the quarantine that an applied statement names, or for a quarantine the runs that name its finding, the newest run of
  each of their scopes and the quarantines of the same subject) and `usage` (the three counts of the limits).
  `EvidenceSet`, `EvidenceEntry` and `EvidenceItem.Run` now hold what a statement says and not the statement; a run
  holds the number of its findings, and the findings of the one run that a decision names are read through `RunFindings`.
  The decisions themselves (`requireReviewable`, `requireQuarantinable`, `requireEligible`) are the same code as before.
  The freeze and the reopening read the summary of the whole incident (no statement, and the findings only of a newest run
  with discrepancies).
- The document that the authorities sign has the same format and the same bytes for the same content (`evidence/1`, no
  bump). A declared scope list adds one line, `scopes=` (the list in code unit order, joined by a comma), right after
  `restored-services`; without a list the line is absent. `EvidenceSetTest.theDocumentIsTheOneThatAnAuthorityRecomputes...`
  recomputes the document from the statements alone, line by line, and compares it with the one built from a summary that
  holds no statement. In the running control plane the binding does the same on every call: it parses the statements, builds the
  document from them and refuses (`EVIDENCE_INCOMPLETE`, 409) when its digest is not the frozen one, so a summary that
  disagrees with its statements (a runtime role that wrote both) is never shown to an authority.
- Limits (properties `ebenyra.recovery-control.evidence.*`, environment `EBENYRA_RECOVERY_EVIDENCE_MAX_*`): 20 runs per
  scope, 64 MiB and 200,000 findings per incident, and 1 MiB per statement. They are checked in `EvidenceService` under the
  lock of the head and again by the trigger `guard_evidence_limits`, to which the service gives the configured values for
  its transaction. **They are technical limits and need an owner decision on the values.** A breach is `EVIDENCE_LIMIT`
  (409), is written to the control log (`EVIDENCE_LIMIT`) and to `evidence_limit_breach` in a transaction of its own, and makes
  the incident ineligible for good (freeze and reopening refuse with `EVIDENCE_LIMIT`): otherwise an older passed run could
  stand as the newest after a newer run that found something was refused.
- The endpoint accepted at most 100,000 characters of Base64 (about 75 KB) for every request, evidence included, so
  a recovery run of more than a few hundred findings could never be stated although the parser allows 1 MiB and Reconciliation
  allows 5,000 findings. Evidence now accepts the Base64 text of 1 MiB (1,398,104 characters). The size of the statement is
  checked exactly when it is read, by the parser, by the use case and by the database.
- Declared scopes: `scopes` in the restore declaration (request, `RestoreDeclaration`, `recovery_incident.restore_scopes`
  written with the declaration while fenced and never again). Refused at declaration, `INVALID_DECLARATION` 400: an empty
  list, a repeated scope, an entry that is not a scope, more than 200 entries, a list with nothing restored. A run for another
  scope is `SCOPE_UNEXPECTED` (409) at the ticket and at the statement. Eligibility needs, for every declared scope, a newest
  run by run sequence that counts for the declared checkpoint and the epoch of the incident: `SCOPE_NOT_EXAMINED` (409) for a
  scope with no run, with only a legacy run, or whose newest run is stale. The incident view says `scopeCoverage`
  `UNDECLARED` or `DECLARED` (renamed `UNKNOWN_LEGACY` and `DECLARED_ONLY` by [S-N3b](#s-n3b-expected-scopes-in-the-backup-manifest-adr-022-option-2-synthetic-data)) and shows `scopes`; the runbook says so.

Observed (container gate, synthetic data, 2026-12-08), after `docker compose down` so that the control cluster is fresh:

`docker compose run --rm test` (format check, Checkstyle, SpotBugs, unit, integration, ArchUnit, end to end) ended
`BUILD SUCCESS` in 10 minutes 46 seconds. Unit tests: money 18, platform 81, wallet 15, ledger 19, transactions 36,
reconciliation 83, recovery-control 80 (65 before). Integration tests: recovery-control 116 (97 before), architecture 120,
financial-e2e 312. No failure in this run. The identical tree was run again in full after the files of the mutation runs were restored: `BUILD SUCCESS` in 10 minutes 37 seconds, the same counts. The Markdown lint (`docker compose run --rm lint`) found 0 issues. Earlier runs of this slice failed, and the failures are listed because they were
real: a Checkstyle rule against `System.out` in my test; two of my unit tests (an overload that the structural test of
`RecoveryIncident` did not list, and two runs of one sequence); a defect of mine, found by `ScopeCoverageIT`, that the scope
list was written by the use case but not by `JdbcIncidents` (four tests failed until it was added); three mistakes of my
tests (a finding identifier shared by two scopes, a ticket sequence of the migration test, the Base64 size of one statement a
byte over the limit); and `TrustRegistryIT`, which needs a control cluster without any trust document and failed on a cluster
that earlier partial runs of mine had already used (the local gate provides a fresh one for each run; no code was at fault).

Measured by `BoundedEvidenceIT.twentyRunsOfFiveThousandFindingsAreDecidedInBoundedTimeAndMemory` (one warm run of each call
in the calling thread; bytes are the allocation of that thread, not the heap of the process, which was not measured; one
machine, one run, so the numbers are indications and not benchmarks):

| Incident holds | What a submission read before (every statement read and parsed) | What it reads now (kept digest, relevant summary, usage) | The whole summary, for the freeze |
|---|---|---|---|
| 1 run of 5,000 findings (669,537 bytes) | 20,015,096 B allocated, 36 ms | 73,296 B, 2 ms | not measured |
| 19 runs of 5,000 findings (12,717,101 bytes, 95,000 findings) | 379,989,280 B allocated, 565 ms | 94,888 B, 2 ms | 56,320 B, 1 ms |

Over HTTP on the same incident: stating the 19 runs (a ticket and a statement of about 670 KB each, parsed once, with its
findings written) took 13,176 ms in all, one quarantine 12 ms, the 20th run 10 ms and the freeze 6 ms. Twenty runs of 5,000
findings is 14 MB of statements and 100,000 findings, well under the defaults. The test asserts, as bounds that are not
the numbers above, less than 8 MiB allocated and 2 s for the reads, and at least ten times less than reading every statement.

Tests that cover this slice (all passed in the gate above): `BoundedEvidenceIT` (decisions with the statements made
unreadable to the runtime role by column privileges, including freeze, unfreeze, approval and reopening, with the one read that
needs the statements refused; the three limits; a refusal audited and the incident never eligible; a race for the last of a
limit; an oversized statement; a summary that disagrees with its statement; the large collection), `ScopeCoverageIT`
(malformed lists; undeclared coverage; partial recovery; an unexpected scope; a list that cannot change; a declaration and a
submission that race), `ControlDatabaseIT` (the limits and the body size counted by the database, the findings checked at
commit, the scope list), `LegacyRunMigrationIT` (backfill equals the statements), `EvidenceSetTest`, `RecoveryIncidentTest`,
`SubmittedEvidenceTest`, `EvidenceLimitsTest`.

Proof that the new guards can fail: each was disabled once with `mutate.sh` (scratch area), the tests below were run, and the
files were restored (the script copies each file back and `diff` shows no difference; the tree was then built and tested green).

| Disabled | Failed |
|---|---|
| A limit breach no longer blocks eligibility | `EvidenceSetTest.aBreachOfALimit...`, `BoundedEvidenceIT.aRunBeyondTheLimit...` and the reopening at the end of the large-collection test |
| Declared scopes not required at eligibility | `EvidenceSetTest.everyDeclaredScope...`, `RecoveryIncidentTest.aDeclaredScopeList...`, `ScopeCoverageIT.everyDeclaredScope...` |
| A run for an unlisted scope accepted | `RecoveryIncidentTest.aRunOfAScopeOutside...`, `ScopeCoverageIT.aSubmissionAndTwoDeclarations...` |
| Stale checkpoint counts; stale epoch counts | `EvidenceSetTest.aNewestRunOfAnotherCheckpointOrEpoch...` (disabled together, so this shows that the pair is covered, not each of the two) |
| The `scopes=` line left out of the document | `EvidenceSetTest.theDocumentOfADeclaredList...`, `EvidenceSetTest.theDocumentIsTheOneThatAnAuthority...` |
| An unlisted scope ignored at eligibility | `EvidenceSetTest.aRunOfAScopeThatTheRestore...` |
| The size of a statement not bounded by the parser | `SubmittedEvidenceTest.aStatementOfMoreThanAMebibyte...` |
| The application check of the limits removed alone | **No test failed.** The trigger of the database raises the same coded refusal, so this guard is redundant in the tests, by design. It is not shown to be necessary |
| The trigger of the database removed alone (migration V7 changed for a fresh cluster) | `ControlDatabaseIT.theDatabaseCountsTheRuns...` and `...theBytesAndTheFindings...`; `BoundedEvidenceIT` still passes (9 of 9) because the application check holds |
| Both limit guards removed | `BoundedEvidenceIT` (findings, bytes, runs, race) and `ControlDatabaseIT.theDatabaseCountsTheRuns...` and `...theBytesAndTheFindings...` |
| The summary query also selects the statement | `BoundedEvidenceIT.everyDecisionIsTakenFromTheSummaryAlone...` (permission denied) and every test that reads the summary |
| The binding not compared with the statements | `BoundedEvidenceIT.aSummaryThatDisagrees...` |
| The check of the scope list removed from the database | `ControlDatabaseIT.aDeclaredScopeListIsKept...` |
| The scope list may change after the declaration (database) | `ControlDatabaseIT.aDeclaredScopeList...`, `ScopeCoverageIT.theListCannotChange...` |
| The size check of the body removed from the database | `ControlDatabaseIT.theDatabaseCountsTheBytes...` |
| The findings of a run not counted at commit | `ControlDatabaseIT.aRunNeedsAllTheFindings...` |

The guards in one row were disabled in the same run, so each failure shows that its group has a test that fails without it.

Not covered, and not claimed:

- N3 is open. A declared list is the operator's own. Nothing derives the scopes from the databases or the backup manifest, a scope
  that nobody declared and nobody ran is not seen, and the stale rule (a newest run of another checkpoint or epoch does not count)
  cannot arise through the API, because a run for another checkpoint or epoch is refused when it is submitted and a declaration
  cannot change; it is shown at the level of the domain only, with stored data that no API can write.
- The run tickets that an incident issues are not limited (each is a small row), and the control log keeps a copy of every kept
  statement, which the byte limit does not count.
- A run statement that a crash left unsent after a ticket was issued is still no obstacle to eligibility of the older run (as
  before this slice); only a refused submission of a limit is.
- The values of the limits are placeholders. Removing the refusal of a limit by configuration (a very large value) removes the bound;
  the database defaults apply only when the control plane gives no value.
- The binding is built from the statements on every call, so reading it is as costly as the old read of an incident; it is
  the one place where that cost is wanted, and the authorities are its only readers.
- The image gate (`scripts/check-images.sh`) and the bootstrap against the real control plane image were not run in this slice;
  `scripts/recovery-bootstrap` was not changed and does not state `scopes`.

### S-WM watermark regression in the same epoch (ADR-019 M5; synthetic data)

What was built. The control plane compares the watermark of a lease request with the floor that it had signed for that
service and epoch before the request. A report below it, from an open gate of the open epoch, is refused with `409
RECOVERY_WATERMARK_REGRESSION`; the regression is kept on the `service_watermark` row of that service and epoch (migration
V8) and is never cleared within the epoch, so a restored counter that catches up with the old floor stays refused. The
first refusal appends a `WATERMARK_REGRESSION` control log entry (service, epoch, reported, floor) and later ones at most
one per 15 minutes (a restored counter moves with every request, so a de-duplication by reported value alone would not
bound the log); the row counts every refused report. Metrics `ebenyra_recovery_watermark_regression_total{participant}` and
`ebenyra_recovery_watermark_regression_active{participant}`; the tag is `participant` and not `service`, because the scrape
labels the control plane's series `service="recovery-control"`. `FenceMonitor` removes its lease on that refusal and
accepts no lease of that epoch or an earlier one afterwards (`HttpFenceLeaseClient` maps only a 409 problem document with
that code to the refusal; anything else stays a retryable "no answer"). Alert `RecoveryWatermarkRegression`, panel
"Recovery watermark regression" and the runbook section "Watermark regression". No incident starts by itself.

Three cases are told apart in code, log and documents: (1) a gate of an older epoch is refused by admission and is no
regression; (2) the same epoch below the floor is detected; (3) the same epoch restored within the last lease interval
before the dump is **not detectable**, and `WatermarkRegressionIT.anUndeclaredRestoreWithinTheLastLeaseIntervalIsNotDetected`
asserts that limit. **A restore of the control plane database and a rollback of the whole stack are not detected and need
the trust anchor of ADR-023, which is not approved and was not built.** No claim of arbitrary rollback detection is made.

Tests added: `WatermarkRegressionIT` in the control plane (8), `FenceMonitorTest` (3 more), `HttpFenceLeaseClientTest` (2),
and `WatermarkRegressionIT` in `tests/financial-e2e` (1: the wallet database is dumped, the service runs on, the database is
restored within the same epoch, the real control plane refuses, the wallet refuses work with `RECOVERY_FENCE_UNAVAILABLE`
and stays refused after its counter passes the old floor). Two assertions of `LeaseIT` that reported below the floor were
changed to report at it. The stand-in control plane of the service tests does not refuse; the real one does.

| Command | Result |
|---|---|
| `docker compose run --rm test sh /src/scripts/container-verify.sh -pl services/recovery-control -am -Dtest=FenceMonitorTest,HttpFenceLeaseClientTest -Dit.test=WatermarkRegressionIT,LeaseIT ...` | Passed after fixing three formatting findings, a Checkstyle finding (`double` in a test) and a SpotBugs finding (`EI_EXPOSE_REP2`, one exclusion entry with the existing rationale): 24 platform and 18 control plane tests, 0 failures |
| `... -pl tests/financial-e2e -am -Dit.test=WatermarkRegressionIT` | Passed, 1 test (48 s) |
| `docker compose run --rm test` (full gate, after `docker compose down`) | `BUILD SUCCESS`: money 18, platform 86, wallet 15, ledger 19, transactions 36, reconciliation 83, control plane 80 unit and 124 integration, architecture 120, financial integration 313, 0 failures, 0 skipped |
| `docker compose run --rm lint` | 0 issues in 165 files |
| `promtool check rules` (`prom/prometheus:v3.16.0`) and a one-off `promtool test rules` of the new alert (not committed) | 9 rules found; the alert is silent at 0 and fires at 1 for the labelled participant |
| `python -c json.load` of the dashboard | valid, panel ids 1 to 9 |

Guards shown to fail when disabled one at a time, then restored (the restored files were compared with a copy):

| Guard disabled | Test that failed |
|---|---|
| The comparison below the floor (`below` always false) | five of eight control plane tests of `WatermarkRegressionIT` and the end-to-end `WatermarkRegressionIT` |
| The regression is sticky (only a report below the floor is refused) | `theRegressionPersistsWhenTheRestoredCounterCatchesUp...` |
| The log interval (always enter) | `theControlLogCannotBeFlooded` |
| The database trigger that refuses clearing a regression | `theDatabaseNeverClearsOrRewritesARegression` |
| The client's latch of the epoch | `FenceMonitorTest.aRefusalForAWatermarkRegressionFencesAndStaysFenced...` |
| The mapping of the refusal in `HttpFenceLeaseClient` | `HttpFenceLeaseClientTest.aConflictWithTheRegressionCodeIsTheStickyRefusal` |

Not covered, and not claimed:

- The image gate (`scripts/check-images.sh`) was edited to look for the new alert and panel and **was not run**; the new metric was
  not scraped from a running Prometheus, so the label handling (`participant` against the scrape's `service`) is argued, not observed.
- With the control plane refusal removed, the end-to-end test would still pass through the client's own latch only if the control plane
  kept refusing; the client latch is shown by its unit test, not by the end-to-end test.
- Case 3, a restore of the control plane database and a rollback of the whole stack are not detected (ADR-023).
- A forged refusal can fence a service: it is unsigned. That is the fail-closed direction and is accepted. A service keeps the latch in
  memory; after a restart it asks again and is refused again while the row stands.
- The gauge `..._active` is in memory: it is 0 after a restart of the control plane until the service asks again.
- Nothing lifts a regression except a later epoch. There is no governed clearing, by design.

### S-DRILL end-to-end disaster-recovery drill (2026-12-08, synthetic data)

What was built. `FullRecoveryScenarioIT` in `tests/financial-e2e`: one drill from money to a reopened kernel, with the real
control plane (keys generated when the test runs) and the real Wallet, Ledger, Transactions and Reconciliation. Two
helpers: `DrillBackup` (a Java port of the coordinated backup and of the independent verification, because the scripts of
`scripts/dr` need `docker compose exec`) and additions to `Databases` (kept dumps under a name, scratch restore, read of a
dump). No product code and no script was changed. The steps, what is real and what is a stand-in, and the refusals asserted
are in the table "Drill evidence" of `docs/operations/disaster-recovery.md`; the test javadoc says the same.

Real results of the drill (the order of the numbered steps of the task):

| Step | Observed |
|---|---|
| 1 to 3 | Checkpoint 1 was taken with an unfinished deposit and checkpoint 2 after it finished; both registered by the registrar and verified by restoring in scratch databases; a non-canonical manifest `MALFORMED_MANIFEST`, the registrar attesting 403, another report `VERIFICATION_MISMATCH`, a manifest naming another dump kept pending and refused by the independent restore |
| 4, 5 | Incident opened by the operator; four other credentials refused; every service fenced (`RECOVERY_IN_PROGRESS`, 503 on a hold and a reversal) |
| 6, 7 | Transactions restored; a pass interrupted by an owner that did not answer (`retrying` 3), Transactions restarted, the next call settled, a retry settled again |
| 8, 9 | Concurrent run refused `RECOVERY_RUN_IN_PROGRESS`; an earlier ticket `RUN_SUPERSEDED`; scope one `DISCREPANCIES` with two `UNKNOWN_OPERATION` findings (Wallet and Ledger) for the forgotten deposit; the empty scope `PASSED` |
| 10 | Quarantine as proposed kept and applied; a different intent and another scope refused (`QUARANTINE_MISMATCH`, `QUARANTINE_NOT_KEPT`); an early freeze refused `EVIDENCE_INCOMPLETE` |
| 11 | Lift attempted for real and refused in the first incident (`LIFT_BASIS_NOT_PASSED`); nothing recorded, quarantine `ACTIVE`. Step 15 (added with ADR-021) lifts it in a later incident |
| 12 | Reopened after two approvals of the two authority keys. Refused: stale digest and technical key as financial (both 403 `RECOVERY_AUTHORIZATION_INVALID`), replay (`APPROVAL_REPLAYED`), a second technical approval (`APPROVAL_ALREADY_PENDING`), one of two, none, wrong credentials. Money 503 until reopened |
| 13 | The routine run after the reopening was `PASSED` (3 wallets consistent, 0 discrepant). It was not forced; it is what happened |
| 14 | Ledger A 125.00 = wallet 85.00 + 40.00 held, B 70.00, C 5.00; one journal and one movement per deposit; hold still active; balances unchanged by quarantine and reopening; wallet A stays frozen (a stake is `WALLET_BLOCKED`) |

Defects and findings (reported, none fixed):

1. **High, design.** A checkpoint that holds an unfinished operation cannot be recovered to. After Transactions is restored
   the operation is `PENDING`; nothing finishes it while the incident is open; Reconciliation counts it in flight, so the
   recovery run is `INCONCLUSIVE` (inFlight 1, discrepant 1), its findings cannot be quarantined (`QUARANTINE_NOT_KEPT`) and
   the incident cannot be frozen. The drill gets past it by declaring a new incident against a checkpoint taken after the
   operation finished. Observed in the drill (incident one of the test asserted it) and, before the test was restructured, in two earlier iterations. **Resolved at development level by ADR-024 and slice H1-D: the drill no longer has a second incident and recovers the original checkpoint.** The code path was not traced
   to a line; the fix is a decision (for example, how a reassertion that an owner acknowledged settles an operation) and
   needs an ADR, so it was not changed. In the runbook as `Unfinished`.
2. **Low.** `GET /v1/reconciliation/discrepancies` returns the findings of every run of the scope, older runs included,
   even after a passed run; an operator has to choose the newest run's findings by run identifier.
3. **Low, by design.** The binding of an incident is readable only after the freeze, so a stale approval can only be shown by
   changing evidence after the freeze. The test does that with a new run ticket of the empty scope after the freeze (which unfreezes the
   incident) and a run statement under it, stated by the credential of Reconciliation (not a run of the service).
4. **Information.** A recovery run asked before the incident reconciles is a recorded `FAILED` run (receipt `NO_TICKET`), HTTP 200.
   A deposit to a frozen wallet is accepted; a stake is not.

Commands and results (one container gate at a time; `MSYS_NO_PATHCONV=1`):

| Command | Result |
|---|---|
| `docker compose run --rm test sh /src/scripts/container-verify.sh -pl tests/financial-e2e -am -Dtest=NoSuchTest -Dit.test=FullRecoveryScenarioIT -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false` | About 15 iterations during development; the failures were mine: two Checkstyle findings (`System.out`, then a logger level), a compile error, and assertions written before observing (a refused early run is a recorded `FAILED` run; the binding exists only when frozen; the code of a refused approval; the post-recovery run `PASSED`; a deposit to a frozen wallet succeeds). Three consecutive runs of the final test passed, 87 s each |
| `docker compose down && docker compose run --rm test` | `BUILD SUCCESS`: money 18, platform 86, wallet 15, ledger 19, transactions 36, reconciliation 83, control plane 80 unit and 124 integration, architecture 120, financial integration 314 (313 plus this one), 0 failures, 0 skipped |
| `docker compose run --rm lint` | 0 issues in 165 files |

Not covered, and not claimed: `restore-coordinated.sh`, `dr-drill.sh` and `scripts/check-images.sh` were not run (no change to them);
a restore of the Wallet or the Ledger in this sequence; a quarantine kept and not yet stated applied when a service dies;
the lift of a quarantine; custody and a signing tool; a drill with real people; timing (no RPO or RTO). The verifier is the
same Java code as the backup job, independent in procedure only. No guard was shown to fail when disabled in this slice (the
drill adds no product guard).

### Fifth independent review of `2113867..76cb056` (2026-12-08, static, read only, not a financial approval)

No Critical finding and no path that moves money. Verdict of the reviewer: development ready for a draft pull request, with
conditions. The reviewer ran nothing; the results below are from the gates of this repository.

| Finding | State |
|---|---|
| M1 eligibility ignored run tickets issued after the newest kept run | Fixed: `EvidenceSet.requireNoRunOutstanding()` at the freeze and at the reopen; a ticket issued while frozen unfreezes and voids the approvals (the owner may prefer a refusal). `RunOutstandingIT` (4), `EvidenceSetTest`; the guard was disabled once and those tests failed |
| M2 proposed ADRs partly implemented | ADR-022 and ADR-023 status lines and the ADR-020 table now say what was built and that the decision is pending the owner |
| M3 a watermark regression has no governed clearing | Decided by the owner (sticky until a subsequent governed recovery epoch, no clear endpoint), tested in [the sixth hardening slice](#sixth-hardening-slice-v9-replaced-tickets-limits-m3-and-the-flaky-tests-2026-12-09-synthetic-data) |
| L1, L2, L3, L4, L5 stale or overclaiming text, a check that could never fail, weak assertions | Fixed; the readability check in `check-images.sh` was shown to fail with a key mounted |
| L7 a finding added to a committed run | Fixed by `V9`, then replaced by `V11` on the owner decision not to make `SECURITY DEFINER` a general pattern (slots and an invoker-rights trigger; see the sixth hardening slice) |
| L6, L9 | Mitigated as far as the tests prove (sixth hardening slice); L8 stays open |
| H1 a checkpoint that holds an unfinished operation cannot be recovered to | **Resolved in the code at development level, ADR-024 (slices H1-B and H1-C).** Transactions resolves, while the kernel stays fenced, the unfinished operations that their owners confirm, and records and escalates the rest (slice H1-B); since slice H1-C the control plane refuses to end reassertion without evidence that every unfinished operation was examined, and refuses to freeze an incident that has an unfinished operation (D5); see the two sections below for exactly what is and is not resolved. Slice H1-D (2026-12-09): the drill recovers the original checkpoint with one incident, and the matrix tests are in [the H1-D section](#adr-024-slice-h1-d-2026-12-09-synthetic-data) |

Two timing tests failed once each during gates and passed on the same tree afterwards: `FenceRaceIT.stepOutcomeRecordedWhileFenced`
and `RecoveryFenceIT.controlPlaneUnavailableFencesAfterTtl` (the second after the host ran low on memory). They were first
treated as flakes that were not investigated; a later review analysed them, and the sixth hardening slice below fixes both
causes.

Not built at that point: governed quarantine lift (ADR-021, built later), an authoritative scope source (ADR-022 option 2, built later), the watermark trust anchor
(ADR-023). G3 and G6 remain pending.

### ADR-024 slice H1-B (2026-12-08, synthetic data)

Transactions only. The control plane evidence kinds and Reconciliation `run/3` are the next slice; the pass statement
`ebenyra-recovery-reassertion-pass/1` and the escalation statements are unchanged. What is built is described in
[ADR-024, Slice H1-B as built](../adr/ADR-024-unfinished-operation-recovery.md#slice-h1-b-as-built), which also lists what is
not. In short: migration `V11` (`restore_operation`, the `RESOLVE` rules, `REASSERT` removed from the update triggers of
`money_operation`, `reservation`, `step_receipt` and `outbox_event`), the pure `UnfinishedClassifier`, the read-only
`OwnerReceipts` port with `HttpOwnerReceipts`, `UnfinishedOperationResolver` wired into `ReassertionService`, the report fields
`inventoryCount`, `examined` and `unfinishedAfter`, and the fix of the second defect (a Wallet denial of a reassertion,
`503 REASSERT_DEFERRED`, was retried for twelve passes and never escalated).

| Check | Result |
|---|---|
| Second defect, shown first | `HttpSagaStepsTest` with the production code unchanged except for a seam that preserved behavior: 2 of 5 failed (`Unknown[HTTP_503_REASSERT_DEFERRED]` instead of a refusal); after the fix 5 of 5 pass |
| Classifier | `UnfinishedClassifierTest`, 19 tests: every operation type and every owner answer of the table, the steps that are asked and not asked, that an absent receipt is never confirmed, rejected or sent for any type and step, and that a legacy, quarantined and blocked operation is never read |
| Resolver with fakes | `UnfinishedOperationResolverTest`, 11 tests: the order of the writes of a chain, only `RESOLVE` admission, reads outside a transaction, a lost compare-and-set, a failure between the read and the write followed by a repeat, an unreadable owner, the rejection of the narrow case, a reservation that moved |
| Reassertion report | `ReassertionServiceTest` (13, four of them new): not settled while an operation was not examined or is uncertain, escalations raised and superseded through the existing mechanism |
| End to end, real services | `UnfinishedResolutionIT`, 12 tests, all pass: a pending deposit with a lost Wallet acknowledgment finished while the gate stays `REASSERTING` (intake refused with `503 RECOVERY_IN_PROGRESS`, no operation created, no new movement or journal, one terminal event, the table append only); a repeated reassertion changes nothing; a reserve with an owner hold; an interrupted finalization and an interrupted cancellation; a finalization with a confirmed binding and no journal (advanced to the journal and escalated, a late saga record loses, the operation does not move while fenced); an owner restored behind (the Wallet restored to before the hold) escalated as `MISSING_RECEIPT_UNCERTAIN` with nothing sent; a competing decision (the Wallet's stored `HOLD_DECIDED`) escalated; an owner that cannot be read keeps the pass unsettled without an escalation and a later pass finishes the operation; a saga that records between the read and the write makes the resolution lose; a pass interrupted after it examined operations resumes with the next pass and finishes once; the database rules of `RESOLVE` |
| Existing drill | `FullRecoveryScenarioIT` failed in the first full gate (1 of 338): it asserted the old defect (run `INCONCLUSIVE`, quarantine refused). The unfinished deposit is now resolved, the run is `DISCREPANCIES` and the quarantine is kept. Only those assertions and their comments were changed |
| Full local gate | `docker compose down`, then `docker compose run --rm test sh /src/scripts/container-verify.sh` (whole reactor): `BUILD SUCCESS`, 13 min 28 s; format, checkstyle, spotbugs, the architecture tests (`ProductionArchitectureTest` 75, `RuleDetectionTest` 45) and 338 integration tests passed. A spotbugs finding for the new collaborator type was fixed by an exact-type entry in `config/spotbugs-exclude.xml`. `docker compose run --rm lint`: 0 issues |

Guards shown to fail, each in a copy of the file that was restored afterwards and compared with `cmp` against the copy taken
before:

| Guard | Change | Result |
|---|---|---|
| Classifier, an absent receipt | an absent receipt classified as `DEFINITIVE_REFUSAL` | `UnfinishedClassifierTest`: 8 of 19 failed |
| Compare-and-set | `attempts = :attempts` removed from the condition of every resolution write | `UnfinishedResolutionIT` (the saga that records between the read and the write): failed, the operation was examined and finished (`expected: 0 but was: 1`) |
| `RESOLVE` gate rule | `RESOLVE` removed from `money_operation_update_admitted` in `V11` (after `docker compose down`, so that the migration ran again) | `UnfinishedResolutionIT`: the finished-deposit test and the database-rules test failed; the log shows `RECOVERY_NOT_ADMITTED: mode RESOLVE may not change money_operation` |

Not proven, and not claimed: a process killed in the middle of a pass (the interrupted pass is simulated by calling the
resolver and restarting Transactions); behavior with more than a handful of operations or with owners that answer slowly;
anything in the control plane (no `pass/2`, `operation/1` or run/3, so D5 is not enforced); the drill with operations that
stay escalated (slice H1-D). D1 to D5 stay open for the owner and the conservative defaults are in force.

### ADR-024 slice H1-C (2026-12-09, synthetic data)

The control plane now judges whether the reassertion examined every unfinished operation, Reconciliation states what it read
as pending, and Transactions states what its passes concluded. What is built is described in
[ADR-024, Slice H1-C as built](../adr/ADR-024-unfinished-operation-recovery.md#slice-h1-c-as-built), which also lists what is
not. In short: `ebenyra-recovery-reassertion-pass/2` and `ebenyra-recovery-operation/1` (Transactions to the control plane),
`ebenyra-recovery-run/3` with `pending-operations` (Reconciliation to the control plane), migration `V10` of the control
plane (the task named `V11`; the control plane's last was `V9`), `EvidenceSet.requireReassertionFinished` and the freeze
rules, the D5 rule, and the evidence document lines that appear only when the new statements exist.

Decisions taken, each stated in the ADR: with a declared restore a `pass/1` is refused as incomplete and never read as a pass
that examined operations; a `run/2` stays valid and readable (additive) but never counts at the freeze (Reconciliation states
only `run/3`, so no flow of the services breaks); an escalation of an unfinished operation is never cleared by a review, and
an operation that the last pass left unfinished blocks the incident even when its escalation was raised under another
reason; a `retrying` of the pass statement counts the operations that must be read again, so a pass that retries nothing
examined all of its inventory; a resolution (`escalation-resolution`) of an `UNFINISHED_` escalation is kept only with the
terminal `operation/1` of that pass.

| Check | Result |
|---|---|
| Control plane domain | `SubmittedEvidenceTest` 15 (7 new: parse, round trip, every rejection of the three statements), `EvidenceSetTest` 42 (12 new: `pass/1` refused with a declared restore and read without one, inventory digest and count mismatch, `UNCERTAIN`, `unfinished-after`, a pass that moved an operation, the escalation presence, D5 with a reviewed escalation, resolution by a later pass, the per-scope pending digest, the document lines), `RecoveryIncidentTest` 11: 68 of 68 pass |
| Control plane database and HTTP | `ControlDatabaseIT` 29 (2 new: the CHECKs of the three summaries as `control_app`, the unique operation per pass, append only), `IncidentLifecycleIT` 33 (7 new, over HTTP: `pass/1` and `run/2` never end an incident with a declared restore, operations accepted only from Transactions and only while reasserting, idempotent restatement, a resolution without its terminal operation refused, an escalated operation ineligible after a review, a later pass that finishes the operation reaching eligibility and reopening, a run that read other pending operations), `LegacyRunMigrationIT` (a database at `V5` and `V6` with `pass/1` and `run/2` rows migrated to the end: the rows read as before with no inventory and no pending operations, and a `pass/2` and an `operation/1` are kept beside them) |
| Transactions | `ReassertionServiceTest` 17 (4 new: `pass/2` and `operation/1` stated in order, the inventory digest recomputed from the lines, an unread operation counted as a step to retry, the empty inventory), `UnfinishedOperationResolverTest` 11 (assertions that what is stated is what was recorded) |
| Reconciliation | `RecoveryRunEvidenceTest` 15 (3 new), `RecoveryRunServiceTest` 24 (4 new: the sorted pending operations of advancing and waiting work, those of a wallet that the Wallet forgot, the union of the two readings of a wallet that disagreed, a run that read too many is `FAILED` and states none) |
| Real control plane, real services | `RealUnfinishedOperationIT`, 2 tests, both pass in their first run: a pending deposit with a lost Wallet acknowledgment is finished by Transactions during reassertion, the real control plane keeps `pass/2`, `operation/1` (class `CONFIRMED`, `WALLET_CREDIT` to `DONE`) and `run/3`, the run is `PASSED` and the incident is frozen for authorization (the evidence document has the new lines); a finalization whose binding the Wallet holds and whose journal is absent is escalated (`UNFINISHED_UNDISPATCHED`), the run is `INCONCLUSIVE`, the freeze is refused `EVIDENCE_INCOMPLETE`, and after an operator reviewed the escalation it is still refused with "a review never clears it" (nothing sent: no journal, the stake still decided). The restore declares nothing restored, as `RealQuarantineEvidenceIT` does; it is not evidence about the restore of a database |
| Existing drill | The first full gate failed 1 of 340 tests: `FullRecoveryScenarioIT` timed out waiting for `AWAITING_AUTHORIZATION`. Cause: the drill hands the control plane a hand-built `run/2` for a spare ticket, and a `run/2` never counts for an incident with a declared restore, which is the rule. Only that statement was changed (a `run/3` that read no pending operation, with a comment); the drill then passed alone in 88 s. The drill was not otherwise changed or redesigned |
| Full local gate | `docker compose down`, then `docker compose run --rm test sh /src/scripts/container-verify.sh` (whole reactor, run after the last source change): `BUILD SUCCESS`, 15 min 17 s; format, checkstyle, spotbugs, the architecture tests (`ProductionArchitectureTest` 75, `RuleDetectionTest` 45) and 340 integration tests of the financial kernel pass, the control plane module 68 unit and 138 integration tests, and the 2 new real-control-plane tests among the 340. The first full gate, taken before the drill statement was changed, failed as the previous row says |

Guards shown to fail. Each change was made to one file, the tests that name it were run in the container (format, checkstyle
and spotbugs skipped for these runs, because a mutated line is not formatted), the file was restored from a copy taken before and
compared with `cmp` (identical every time). `docker compose down` preceded each database run so that the migration ran
again. Failures are listed by the first tests that failed.

| Guard | Change | Result |
|---|---|---|
| A `pass/1` is refused with a declared restore, leaving reassertion | the refusal replaced by an early return | `EvidenceSetTest` 1 failed (`aPassOfVersionOneIsRefusedAsTheLastPass...`) |
| The same, at the freeze | `requireExamined` no longer called by `requireEligible` | 2 failed (the same test and `anUncertainOperationIsNeverAFinishedReassertion`) |
| The same, when leaving `REASSERTING` | `requireExamined` no longer called by `requireReassertionFinished` | 7 failed |
| Through the incident | `RecoveryIncident.startReconciliation` passes no declaration | `IncidentLifecycleIT` 4 failed over HTTP |
| Examined equals inventory | `!examination.complete()` made false | `EvidenceSetTest` 1 failed |
| Operations as many as the inventory | the count comparison made false | 1 failed |
| Inventory digest recomputed | the digest comparison made false | 1 failed |
| No operation uncertain | the `UNCERTAIN` filter made impossible | 1 failed |
| `unfinished-after` is what the operations leave | comparison made false | 1 failed |
| The last pass moved nothing | the moved or terminal filter made false | 1 failed |
| Escalated operations have a standing escalation | the missing-escalation filter made false | 1 failed |
| D5, an `UNFINISHED_` escalation is not cleared by a review | `requireNoUnfinishedEscalation()` removed | 1 failed (`anEscalationOfAnUnfinishedOperationIsNeverClearedByAReview`) |
| An unfinished operation blocks the incident however escalated | `requireNoOperationUnfinished` removed | 2 failed |
| A `run/2` never counts with a declared restore | the refusal replaced by a skip | 1 failed |
| The newest run read the operations that the pass left | the digest comparison made false | 1 failed |
| A resolution needs the terminal operation of that pass | the `ended` check made false | 1 failed (`ESCALATION_NOT_RESOLVED` not raised) |
| The same, over HTTP | the database query that loads the operations of the pass made empty | `IncidentLifecycleIT` 1 failed (a legitimate resolution refused) |
| A finished pass examined all of its inventory (submission) | the parse rule made false | `SubmittedEvidenceTest` 1 failed |
| The pending operations of a `run/3` are read | the parse ignores them | 4 failed (2 `EvidenceSetTest`, 2 `SubmittedEvidenceTest`) |
| CHECK, a pass that applied nothing examined all | `OR true` | `ControlDatabaseIT` 1 failed |
| CHECK, an operation is at `DONE` exactly when `CONFIRMED` | the clause removed | 1 failed |
| CHECK, examined not above the inventory | `BETWEEN` weakened | 1 failed |
| CHECK, a count of zero is the digest of nothing | the clause removed | 1 failed |
| One operation statement per pass and operation | the unique index made non-unique | 1 failed |
| CHECK, pending columns only on a ticketed run | `coalesce` removed | 1 failed. The test found a hole in the first version of `V10`: a CHECK that evaluates to NULL passes, so a row that was no run could state pending operations; fixed with `coalesce` before the gates below |
| Transactions, retrying counts operations to read again | `statedRetrying = retrying` | `ReassertionServiceTest` 1 failed |
| Transactions, operations are stated | the statement loop removed | 1 failed |
| Transactions, inventory digest sorted | `.sorted()` removed | 1 failed |
| Transactions, `examined` stated | `inventory` stated in its place | 1 failed |
| Resolver, what is stated is what was recorded | `step-after` stated as the step before | `UnfinishedOperationResolverTest` 1 failed |
| Reconciliation, the pending of the accepted reading | its `addAll` removed | `RecoveryRunServiceTest` 2 failed |
| Reconciliation, a wallet that the Wallet forgot | its read removed | 1 failed |
| Reconciliation, the second reading | its `addAll` removed | 1 failed |
| Reconciliation, too many pending | the `FAILED` condition made false | 1 error (the statement constructor refuses it) |
| Reconciliation, sorted and distinct, covered by the digest, stated | each removed in turn | `RecoveryRunEvidenceTest` 2, 1 and `RecoveryRunServiceTest` 2 plus `RecoveryRunEvidenceTest` 1 failed |

One mutation did not fail any test and is recorded as equivalent: stating `resolution.classification()` instead of the
recorded class in the resolver, because after a competing decision the code reassigns `resolution` to the competing
resolution, so both are the same value.

Not proven, and not claimed: a process killed in the middle of a pass; behavior with the bound of 100,000 operations (the
bound is parsed, checked by the database and tested at its edge in the unit tests, and no run reaches it); a real restore of a
database with the real control plane and an operation that stays escalated (slice H1-D; `RealUnfinishedOperationIT` declares
nothing restored); that Transactions' class of an operation is true (the control plane cannot check it); anything about a
production deployment. D1 to D5 stay open for the owner.

### ADR-024 slice H1-D (2026-12-09, synthetic data)

Tests and documentation only. Product code was not changed: the new tests revealed no defect. What is proven, test by test,
and what is not, is in [ADR-024, Slice H1-D as built](../adr/ADR-024-unfinished-operation-recovery.md#slice-h1-d-as-built);
this section records the changes and the real results. Owner's criterion: the drill recovers the **original** checkpoint
that holds an unfinished operation, with no workaround. The criterion is met at development level.

| Change | File |
|---|---|
| The drill has one incident and one checkpoint. The second checkpoint, the second incident and the earlier assertions of the stuck incident were deleted, not kept as a fallback. The reassertion of the original checkpoint resolves the pending deposit while fenced (already in the pass in which the credits cannot be delivered), intake stays 503 and no operation is created; then the run, quarantine, freeze, two approvals, reopening, routine run and final invariants (one journal, one movement, exactly one terminal event, no standing escalation) | `FullRecoveryScenarioIT` |
| Five new end-to-end tests with real services: payout whose capture the Wallet applied (finished, `SETTLED_PAYOUT`); payout journaled and never captured (escalated at the capture, nothing sent); lost Ledger acknowledgment in a checkpoint (`CONFIRMED/FINISHED/LEDGER_POST/DONE`); one checkpoint restored three times and reasserted three times; Transactions as its own process ended by SIGKILL twice in the middle of reassertion passes, then resumed by a third process | `UnfinishedResolutionIT` (12 to 17 tests) |
| The real control plane also refuses to reopen an incident whose escalated operation an operator reviewed, intake stays 503 and the phase stays `RECONCILING` (one added block of assertions) | `RealUnfinishedOperationIT` |
| ADR-024 status and a new section "Slice H1-D as built", the drill table and the two known-limit rows of the runbook, this section | `docs/adr/ADR-024-...md`, `docs/operations/disaster-recovery.md`, this file |

Real results (one container gate at a time, `MSYS_NO_PATHCONV=1`; `docker compose down` before the full gate):

| Command | Result |
|---|---|
| `docker compose run --rm test sh /src/scripts/container-verify.sh -pl tests/financial-e2e -am -Dtest=NoSuchTest -Dit.test=FullRecoveryScenarioIT -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false` | Four runs while the test was rewritten, three failed for my own reasons: two spotless format violations (the format gate reports them; a one-off `spotless:apply` in the container and a patch fixed them), and the signing step failed with `INCIDENT_SUPERSEDED` because I had deleted the write of the incident file that the bootstrap program reads (restored). The fourth run passed: 1 test, 71.6 s, with the original checkpoint recovered |
| the same with `-Dit.test=UnfinishedResolutionIT` | First run: 16 of 17 passed; the kill test failed to start its child (`The lease must be at least twice the downstream read timeout`: my child arguments lacked the lease, as `AbruptTerminationIT` has it). After adding `--ebenyra.recovery.lease=700s` the kill test passed alone (19.9 s: two SIGKILLs, each asserted by the helper as exit status 137 with no shutdown hook). The other 16 were not run again alone after that change; they were in the full gate |
| the same with `-Dit.test=RealUnfinishedOperationIT` | 2 of 2 passed, 106.9 s |
| `docker compose down`, then `docker compose run --rm test` (whole reactor, run after the last source change of the tests) | `BUILD SUCCESS`, 15 min 43 s: format, checkstyle, spotbugs, the architecture tests and 345 integration tests of the financial kernel (340 before, plus the five new ones), 0 failures, 0 skipped; unit and integration totals of the other modules are in the build output (18, 87, 15, 19, 79, 90, 100, 138 and 120 tests in their reports) |

Guard shown to fail. The one product line that the drill depends on, `resolution = resolver.resolve(...)` in
`ReassertionService`, was replaced by `UnfinishedOperationResolver.Result.none()` in a working copy (format, checkstyle and
spotbugs skipped for that run). `FullRecoveryScenarioIT` failed at the assertion that the pending deposit was finished in the
first pass (`FullRecoveryScenarioIT.java:597`). The file was restored from a copy and `cmp` showed it identical. The new
kill, Ledger-acknowledgment, repeated-restore and payout tests were **not** each mutated.

Flakes: none seen in these runs. The two timing tests that failed once before (`FenceRaceIT.stepOutcomeRecordedWhileFenced`,
`RecoveryFenceIT.controlPlaneUnavailableFencesAfterTtl`) passed in the full gate.

Matrix of the owner's mandate against the tests, and what is not covered:

| Item | Covered by | Not covered |
|---|---|---|
| Pending deposits | `UnfinishedResolutionIT` (pending deposit with a lost Wallet acknowledgment, second reassertion, unreadable owner, compare-and-set, interrupted pass), `RealUnfinishedOperationIT` (real control plane), the drill (original checkpoint) | |
| Pending withdrawals | reserve test; new payout tests (capture confirmed; journaled and not captured) | a payout with a lost binding acknowledgment has no test of its own (the finalization test of the same step stands for it) |
| Incomplete reservations | pending reserve (finished); owner restored behind (escalated) | |
| Interrupted settlement and cancellation | interrupted finalization; interrupted cancellation | `REVERSE` end to end (classifier unit tests only) |
| Lost owner acknowledgments | Wallet: deposit, finalization, cancellation, reserve; Ledger: new test | |
| Partially applied operations | binding held and journal absent (existing); journal held and capture absent (new); real control plane `RealUnfinishedOperationIT` | |
| Competing financial decisions | competing decision test (loss against a forgotten win; no second decision) | a competing decision in the real control plane |
| Repeated crashes during recovery | new SIGKILL test (twice, two kill points); simulated interrupted pass; restart in the drill | a kill during the `RESOLVE` transaction itself; a kill of an owner or the control plane during a pass |
| Repeated restores and reassertions | new test (three restores, three reassertions); second reassertion; the drill's retry | a restore after reassertion began under the same incident |
| Operations that cannot be resolved safely | owner restored behind, competing decision, partial finalization and payout (all escalated, nothing sent); `RealUnfinishedOperationIT` (freeze refused before and after an operator review, reopening refused) | an escalated operation combined with a real restore and the real control plane in one drill; a reopening with approvals (no binding exists to sign); legacy, quarantined and blocked operations end to end |

D1 to D5 stay open for the owner and the conservative defaults are in force. Nothing here is a production claim.

### Sixth hardening slice: V9 replaced, tickets, limits, M3 and the flaky tests (2026-12-09, synthetic data)

Owner decisions that this slice carries out: `SECURITY DEFINER` is not a general pattern and the mechanism must not rely on
`xmin` or elevated privileges (V9); a ticket issued while the evidence awaits authorization returns the incident to
reconciling and voids the approvals, with bounded handling of abandoned tickets; the provisional limits are approved
(20 runs per scope and incident, 64 MiB, 200,000 findings, 1 MiB per statement); a watermark regression stays until a
subsequent governed epoch. Nothing here is a production claim, and the owner still decides the values.

What changed:

- **V11, finding slots.** Drops the trigger and the `SECURITY DEFINER` function of V9. `run_finding.ordinal` (unique
  per run, at least 1, backfilled in the order of the finding identifiers, with a stop if a run has other findings than it
  states), and the trigger `guard_run_finding_slot` (invoker rights, `search_path = pg_catalog, pg_temp`, every name
  qualified, `EXECUTE` revoked from `PUBLIC`, default `EXECUTE` of `PUBLIC` revoked for later functions of the owner). A finding is
  refused for a run that its transaction cannot see (`RF001`, fail closed), a run whose row is not version 2 (`RF002`; a `run/3`
  is version 2 as well, its pending columns are what tell it apart) and a slot outside 1 to the stated count (`RF003`); a taken
  slot is refused by the unique constraint (`23505`). With the deferred check of V7 (a committed run has all its findings), every
  slot of a committed run is taken. `JdbcIncidentEvidence` inserts with `unnest ... WITH ORDINALITY`.
- **V12, limits and tickets.** `recovery_limits` (one row, owner-written, `SELECT` only for the runtime role, CHECK
  constraints for the hard ceilings, no delete or truncate), filled by the `afterMigrate` callback from placeholders that
  `RecoveryControlConfiguration` sets from the validated properties (plain integers, never raw text). The trigger of the
  evidence limits reads the table, not a setting. `guard_run_ticket` also bounds outstanding tickets and the total of a
  scope (`RT001`, `RT002`). `run_ticket_refusal` records the refusals that reached the control log.
- **Application.** `EvidenceLimits` and the new `TicketLimits` have hard ceilings and refuse what is not positive or is above
  them (the start stops); `EvidenceService.issueRunTicket` states a reason and the superseded ticket in the `RUN_TICKET` entry,
  voids with the reason `RUN_TICKET_ISSUED`, refuses beyond a bound with `RUN_TICKET_LIMIT` (409) and enters the refusal in the
  log at most once in 15 minutes for a scope; `IncidentService.binding` refuses with `BINDING_TOO_LARGE` when more is kept
  than the configured byte limit.
- **Tests that are not production code.** `Kernel.await` has a deadline on the monotonic clock, bounds each call of the
  supplier by the time that is left and says in its failure how many attempts, how long and what the last value was; the raw
  JDBC connections of the tests (`Kernel.connect`, `Kernel.administrator`, not the URL of the services) have a connect
  timeout, a socket timeout and a statement timeout; `junit-platform.properties` sets a default timeout of 15 minutes as a
  backstop; `TestControlPlane.delayLeaseAnswers` delays each lease answer.

Tests added or changed (what each shows is in its name):

| Test | Shows |
|---|---|
| `FindingSlotIT` (11) | late slot N+1 refused (`RF003`), taken slots `23505` by their slot and by their identifier, slot 0 and below refused, zero-finding run takes none, a legacy run and a missing run are refused, a `run/3` is stored as version 2 and slotted like a `run/2`, a short run is refused at commit, two connections (an uncommitted run refuses another transaction's finding at once, two transactions that keep the same run wait for each other and the second gets `23505` after the commit), savepoint released kept and rolled back refused, the privileges of `control_app` (`has_table_privilege`, `has_column_privilege`, `has_schema_privilege`, `has_database_privilege`, `SET session_replication_role`, `ALTER TABLE ... DISABLE TRIGGER`, `DROP TRIGGER`, `CREATE` of a table, a temporary table and a function), and the catalog (no function of `public` has `prosecdef`, the guard has a fixed search path and no `xmin`, no right to execute for `PUBLIC`, a function that the owner adds later is not executable by `PUBLIC`) |
| `ControlDatabaseIT` (31, +2) | limits table read only, a session setting no longer lifts a limit, ceilings, outstanding and total ticket bounds in the trigger |
| `LegacyRunMigrationIT` (2, +1) | V10 rows get their slots and the limits table is filled; V11 stops, changing nothing, when a run has other findings than it states |
| `TicketHardeningIT` (10) | only the Reconciliation credential (seven credentials, five tries each, nothing written, no entry), phases, reason and superseded ticket in the entry, the void with audit entries, stale approvals can not reopen (replay and a fresh nonce), twelve concurrent requests give exactly five gapless tickets and one refusal entry, the cap and the way on, refusal entries once per 15 minutes and scope (and append only), the total ceiling, the trigger around the application, twelve configurations that stop the start |
| `BoundedEvidenceIT` (14, +4) | application and database limits compared after each start and restart, ceilings stated exactly and one more, the control log copy equals the evidence bytes and a refusal copies nothing, the binding at a 1 MiB cap is exactly the kept bytes in Base64, `BINDING_TOO_LARGE` when the limit was lowered below what is kept, nothing deleted |
| `WatermarkRegressionIT` (9, +1) | no role (updates and upserts, runtime and owner), no port operation and no HTTP route clears or lowers a regression; only a later epoch has a clean row |
| `RecoveryControlPropertiesTest`, `TicketLimitsTest`, `EvidenceLimitsTest` | validation, ceilings, the placeholders, the rate of the refusal entries |
| `FenceRaceIT` (6, +1), `RecoveryFenceIT` (18) | the flaky tests, below |

The flaky tests, analysed against the code:

- `FenceRaceIT.stepOutcomeRecordedWhileFenced`: the control plane has a service's report when the service asks, before the
  service has the answer, so `awaitAcknowledged` did not mean that the monitor in the process of Transactions held a lease,
  and the admission of `RECORD` needs one. The test now also waits (`awaitLeaseHeld`) until the gate of Transactions is
  `epoch|FENCED` and its `FenceMonitor` holds a valid lease of that epoch in phase `FENCING` or `FENCED`; no retry, the assertions
  are unchanged. `stepOutcomeRecordedWhileFencedWhenTheControlPlaneAnswersSlowly` runs the same body with every lease answer
  delayed by 500 ms (below the 1 s request timeout). **Shown to fail before the fix:** with the wait removed (the mutation was run
  once and restored), the delayed test failed with `Problem: No valid recovery lease is held` at the `admittedRun`; with the wait it
  passes. The undelayed test passed in that mutated run, which is why the delay is needed to show the old failure at will.
- `RecoveryFenceIT.controlPlaneUnavailableFencesAfterTtl` and the same pattern in `reopen()`, `controlPlaneUntrustedKeyFences` and
  `anOpenStateWithoutItsProofFences`: each poll created a new deposit under a fresh key and waited for exactly 200, but 202 is a
  legitimate pending answer. The tests now wait for what they mean (Wallet, Ledger and Transactions each hold an OPEN lease of the
  epoch with intake, a lease with the stated time-to-live, or no lease at all) and send one request under one key, accepting 200 or
  202 and waiting for `SUCCEEDED` on 202.
- `Kernel.await`: the supplier ran in the calling thread, so a call that never returned could outlast the deadline (and the
  deadline came from `Instant.now()`). Now a monotonic deadline bounds every call. Not shown by a test of its own; the proof is
  that the two classes above pass and that no test waits without end.

Mutation runs (each run once and restored in the working tree):

| Mutation | Result |
|---|---|
| `CREATE TRIGGER run_finding_slot` removed from V11 | `FindingSlotIT` 8 of 11 failed and `BoundedEvidenceIT.aFindingCanNotBeAddedToARunThatIsAlreadyCommitted` failed (the other three do not depend on the trigger: a short run is refused at commit, the two-writer wait on the key, and the catalog check) |
| V12 trigger without the outstanding check, and `UPDATE` granted on `recovery_limits` | `TicketHardeningIT.theDatabaseRefuses...`, `ControlDatabaseIT.ticketsOfAScopeAreBounded...` and `ControlDatabaseIT.theRuntimeRoleCanNeitherChangeTheLimits...` failed |
| `awaitLeaseHeld` removed with the delay | see above |

Not covered, and not claimed: the memory of the process that builds a binding of a full incident (the 64 MiB default would give a
response of about 86 MB in Base64; nothing measured it); a ticket flood from the Reconciliation credential below the bound
(it can hold an incident ineligible, never authorize one); the owner role (it can change the limits within the ceilings, disable
a trigger or write rows); a restore of the control database; every test of the Reconciliation service, which still asks a new
ticket for every run and does not state a run under the newest ticket after the bound is reached (the operator's way on is a new
incident); the effect of the timeouts and of `Kernel.await` on the other end-to-end classes beyond the full gate below.

Full gate (`docker compose down`, then `docker compose run --rm test`, 2026-12-09): `BUILD SUCCESS` in 16 minutes 3 seconds after
two earlier full runs that failed for reasons of this slice, listed because they were real. Unit tests: money 18, platform 87,
wallet 15, ledger 19, transactions 79, reconciliation 90, recovery control 107; integration tests: recovery control 167,
architecture 120, financial end to end 346; 0 failures, 0 skipped. The failures of the earlier runs: `ReopenIT.newEvidenceVoidsApprovals`
(a run's ticket now voids the approvals with the reason `RUN_TICKET_ISSUED`, so the expectation changed);
`IncidentLifecycleIT.ticketsAndSubmissionsThatRaceAreOrderedByTheControlPlane` (it asked twelve tickets at once, more than the
default bound of five, so it now states the ceiling of 20); and the ArchUnit rule "the composition root only wires"
(`RecoveryControlProperties.migrationPlaceholders` called the limit records of the domain; it now reads the resolved values of
the configuration itself). The rule was not frozen or excluded. `docker compose run --rm lint` found 0 issues in 166 files.


### Database role boundaries (2026-12-09, synthetic data)

Owner mandate: review and strengthen the role boundaries of the four financial databases and of the control database,
separate migration, runtime, gate, backup, restore and read-only access, test the real privileges, document the threat
model and do not claim protection against a fully compromised database administrator. `SECURITY DEFINER` is not a
general pattern.

What was built:

- **Roles** (`deploy/postgres/init-service-dbs.sh`): per database `_owner`, `_app`, `_gate` (the four financial services
  only, `EBENYRA_GATE_SERVICES`), `_backup` and `_ro`; one cluster role `dr_restore` (`CREATEDB`, `SET ROLE` to the owners
  without inheriting, `EBENYRA_RESTORE_ROLE`). `compose.yaml` and `deploy/compose.sandbox.yaml` set both variables on the
  financial cluster and pass `EBENYRA_DB_GATE_PASSWORD` to the four services. The control cluster has no gate and no restore
  role (reason in migration V13 and the runbook).
- **Grants**: `wallet` V10, `ledger` V6, `transactions` V12, `reconciliation` V11, `recovery-control` V13. The runtime role loses
  `UPDATE` on the gate columns and `INSERT` on the gate event table. The gate role gets exactly the gate. `_backup` and
  `_ro` get `SELECT` on all tables (and `_backup` on sequences), with default privileges for later tables. Grants to a
  role that does not exist are skipped with a notice; the revocations always run.
- **A finding that changed the design**: `SELECT ... FOR SHARE` of the gate row, which admission takes, needs `UPDATE` on
  a column in PostgreSQL (checked on the image: `permission denied` with `SELECT` only, allowed with `UPDATE (a)`;
  `LOCK TABLE ... IN ROW SHARE MODE` is denied too). The runtime role therefore keeps `UPDATE (singleton)` and a new
  trigger (`recovery_gate_writer_only`) refuses an update of the gate by a role that cannot update `epoch`. The first
  design, "the runtime role loses all `UPDATE` on the gate", would have made admission fail.
- **Gate pool** (`libs/platform`): `GateDatabaseProperties` (`ebenyra.gate-db.*`), `GateDatabase` (a Hikari pool that is not a
  `DataSource` bean, so it does not replace the runtime data source), `FenceConfiguration` builds the coordinator from it.
  No default and no fallback to another role, tests included: a missing credential or a gate role equal to the runtime role
  stops the service (a `current_user` check on both pools before the first gate change). Decision recorded in ADR-020.
- **Scripts**: `pg_dump` as `<svc>_backup`, scratch databases created and restored by `dr_restore` (`pg_restore --role`), every
  read of a copy as `<svc>_backup`, live reads as `<svc>_ro`, and only the live swap as `sandbox_admin` (break-glass, said in the
  scripts). `dr_psql_as` and the consistency export no longer hide a refused read behind a pipeline, because a refused
  read of a narrower role would otherwise look like an empty list.
- **Audit of `SECURITY DEFINER`**: one function in the repository ever had it (recovery-control V9, replaced by V11); none in
  Reconciliation V9 or any other migration, test or script. Catalog tests now assert none exists in any financial database
  or in the control database, with a list of justified exceptions that is empty.
- **Tests**: `DatabasePrivilegesIT` (19 tests, real roles, financial end to end), `ControlRolesIT` (6 tests),
  `GateDatabaseTest` (4 unit tests); `RecoveryFenceIT` and `Kernel` changed to the gate pool (the forged-gate tests now
  forge as the gate role, because the runtime role can no longer write the gate at all).

Results (this working tree, not committed):

| Check | Result |
|---|---|
| `DatabasePrivilegesIT` + `GateDatabaseTest` (targeted gate, `-Dit.test`) | 19 and 4 tests, 0 failures |
| `ControlRolesIT` + `ControlDatabaseIT` (targeted gate) | 6 and 31 tests, 0 failures (first run: 1 failure in `ControlRolesIT`, a test that assumed `control_head` has a row in a migrated-only database; fixed and re-run) |
| Full gate (`docker compose down`, then `docker compose run --rm test`, no filter) | `BUILD SUCCESS` in 16 minutes 48 seconds. Unit tests: money 18, platform 91, wallet 15, ledger 19, transactions 79, reconciliation 90, recovery control 107; integration tests: recovery control 173, architecture 120, financial end to end 365; 0 failures, 0 skipped. SpotBugs, formatting and the ArchUnit rules ran inside it and passed; no rule was frozen or excluded |
| `sh scripts/check-images.sh` (once, at the end, because compose, deploy and scripts changed) | Exit 0, "Image gate passed." in 13 minutes: the sandbox starts with the gate pool and the new roles, the drill of `scripts/dr` passed with the dump as `_backup` and the scratch restore as `dr_restore`, every database was restored by the older drill with identical data and the gate privileges re-checked, the images were scanned (no fixable HIGH or CRITICAL finding) |

Failures on the way, kept because they were real: the first targeted run failed SpotBugs (`EI_EXPOSE_REP` on a getter of the
gate pool's transaction manager, `BX_UNBOXING_IMMEDIATELY_REBOXED` on the pool size), fixed by building the coordinator
inside `GateDatabase` and by an `int` pool size; the second run failed 11 of 19 tests of the new class because the test did
not start Reconciliation (its database stays empty until it runs), asserted `permission denied` where PostgreSQL says
`must be owner`, and dropped a scratch database with `FORCE`, which a non-superuser may not do while another role's session is
still ending (the drop now waits for the last session instead).

Mutation proof (each run once, on `wallet` V10, `DatabasePrivilegesIT` only, file restored afterwards and checked equal):

| Mutation | Result |
|---|---|
| The two `REVOKE`s from `wallet_app` removed (the runtime role keeps `UPDATE` on the gate and `INSERT` on its events) | 3 of 19 failed: `theRuntimeRoleHasNoRightToWriteTheGateOrItsEvents` (`wallet_app may update recovery_gate.epoch`), `aStatementOfTheRuntimeRoleCannotMoveTheGate...`, and the dump test (the restored privileges are no longer the boundaries) |
| `recovery_gate_writer_only` trigger removed | 1 of 19 failed: `aStatementOfTheRuntimeRoleCannotMoveTheGate...` (the key-column update that exists for the lock is no longer refused) |
| `recovery_require_gate_writer` made `SECURITY DEFINER`, `SELECT` on `wallet_account` granted to `wallet_gate`, `INSERT` on `outbox_event` granted to `wallet_backup` | 5 of 19 failed: the catalog test, the detector self-test, `theGateRoleHasNoRightOnAnyOtherTableOrSequence`, `backupAndReadOnlyRolesReadEveryTableAndWriteNone` and `aStatementOfTheRuntimeRoleCannotMoveTheGate...` |

A first attempt at these runs applied no mutation (the helper script was read from a path that Python could not open) and
ran 19 of 19 green; that run is only a second pass of the unmutated test, and it is not counted as proof.

Not covered, and not claimed:

- Anything against a role that already holds the right: owners (they can disable triggers and rewrite rows), superusers,
  `dr_restore` used as an owner, a process that holds more than one credential (a service holds runtime, gate and, through
  Flyway at start-up, owner credentials). The runtime role can still state `ebenyra.admission` and reset its timeouts.
- Authentication: the sandbox trusts local connections, so the scripts and the `pg_dump` and `pg_restore` of the tests prove
  privileges, not passwords. Passwords are synthetic; none is production material.
- The control database has no restore role and no script restores it; its dump by `control_backup` is restored in a test by
  its administrator.
- Mutations on `ledger`, `transactions`, `reconciliation` and `recovery-control` migrations were not run; the tests loop over
  all four services, and the migration text is the same template, so the same assertions apply, but only `wallet` was mutated.
- A migration job apart from the services, so that a service process holds no owner credential.
- Production role provisioning, credential custody and rotation, row-level security, column masking, encryption of dumps.
- After the image gate ran, two `printf` format strings of `scripts/dr/lib.sh` were rewritten from a literal line break to `\n`
  (and a stray carriage return removed), with the same meaning. A shell test of `dr_psql_as` (carriage returns removed, a
  failing command propagates) passed; the image gate was not run again after that edit.

### S-N3b expected scopes in the backup manifest (ADR-022 option 2; synthetic data)

Scope of this slice, approved by the owner on 2026-12-09: the versioned `ebenyra-backup/3` manifest with `expectedScopes`,
derived by the backup procedure, recomputed by the independent verifier, required by the control plane, with a declaration
that can only add. **N3 is not closed and stays a production blocker**; see "Not covered" below and
[ADR-022](../adr/ADR-022-recovery-scope-coverage.md).

What was built (all in the working tree, not committed):

| Piece | Where |
|---|---|
| `ExpectedScopes` (derivation `distinct-tenant-book/1`, sources ledger, wallet, transactions, sorted lowercase union, digests, at most 200) | `services/recovery-control` domain |
| `BackupManifest` carries it optionally: third format with it, second format without it, one encoding each; a second manifest is never read as one that states none | `BackupManifest`, `CanonicalManifestReader` |
| `RestoreDeclaration`: `scopeBasis` (`MANIFEST`, `FLOOR`, `NONE`), `expectedScopes`, coverage `VERIFIED_FROM_MANIFEST` (only with a third manifest and every scope-stating service restored), `DECLARED_ONLY`, `UNKNOWN_LEGACY`; required scopes are the union, so a declaration only adds | `RestoreDeclaration`, `RecoveryIncident.declareRestore`, `EvidenceSet` |
| Migration V14: `restore_scope_basis`, `restore_expected_scopes` on the incident, written once with the declaration (guard trigger, CHECK function with its own `EXECUTE` grant) | `V14__expected_scopes.sql` |
| The newest registered third manifest is the floor (and the floor of checkpoint zero) | `BackupCheckpoints.newestStatingScopes` |
| The evidence document gains `expected-scopes=` and `coverage=` only when a third manifest is involved; the incident view gains `scopeBasis` and `expectedScopes` and renames the coverage values | `EvidenceSet.document`, `IncidentView` |
| The one versioned statement per source; the backup job derives, the verifier recomputes and refuses any difference, the drill checks it | `scripts/dr/scopes.sql`, `lib.sh` (`dr_scopes`), `backup-coordinated.sh`, `verify-backup.sh`, `dr-drill.sh` |
| The Java port of the job and the verifier reads the same `scopes.sql`; the drill has two real scopes | `DrillBackup`, `Kernel.fundedWalletInOtherScope`, `FullRecoveryScenarioIT` |

Tests added: `ExpectedScopesTest` (6, unit: round trip, v2 never reinterpreted, relabelled and inconsistent manifests,
tampered list and digest, bounds, report lines), `EvidenceSetTest` and `RecoveryIncidentTest` (new cases: a declaration cannot
remove an expected scope, a scope that nobody ran is `SCOPE_NOT_EXAMINED`, an unexpected scope `SCOPE_UNEXPECTED`, an empty
manifest passes, bases and the floor, coverage of a surviving service, document lines present only for a third manifest),
`ExpectedScopesIT` (11, real control plane and database: registration of a third and a second manifest, a tampered third
manifest refused with nothing kept, partial recovery ineligible, a declaration that adds and cannot remove, the database
refusing a write after the declaration, a second manifest with a later third one as the floor, checkpoint zero, an empty floor,
a surviving service and a listed scope of one), and the drill `FullRecoveryScenarioIT` (a third manifest that states exactly
two real scopes, a scope list that disagrees with its digest refused at registration, two forged lists that are consistent in
themselves kept pending and refused by the verifier's recomputation, a declaration that lists one scope while the manifest
states both, `SCOPE_NOT_EXAMINED` until the second is run, `expected-scopes=` and `coverage=DECLARED_ONLY` in the signed
document).

Results (container gates; one at a time; host free memory 9.7 to 13.3 GB before each; `docker stats` showed the test container
at 1.4 to 1.6 GiB and the two databases at 0.1 to 0.3 GiB each, so nothing looked excessive; `docker compose down
--remove-orphans` after each, and no `ebenyra-backend-` container was left):

| Run | Result |
|---|---|
| Targeted (`ExpectedScopesTest`, `EvidenceSetTest`, `RecoveryIncidentTest`), first run | 1 failure: `noPathToOpenExceptReopen` lists the methods that return an incident by reflection and did not know the third `declareRestore` overload. Fixed in the test |
| Targeted ITs (`ExpectedScopesIT`, `ScopeCoverageIT`), first run | 16 of 16 errors at set-up: `permission denied for function valid_expected_scopes`. Migration V11 removed the default `EXECUTE` of PUBLIC on functions, so the CHECK function needed a `GRANT EXECUTE` to the runtime role. Fixed in V14 |
| Targeted (`ExpectedScopesIT`, `ScopeCoverageIT`, `ControlRolesIT`, `CheckpointRegistrationIT`, `ControlDatabaseIT`) | 5, 11, 6, 11 passed; `ControlDatabaseIT` 1 of 31 failed: `theRuntimeRoleHasOnlyTheListedPrivileges` lists the updatable columns of the incident and now has two more. Fixed in the test |
| Targeted unit (after the fixes) | `EvidenceSetTest` 47, `RecoveryIncidentTest` 12, `ExpectedScopesTest` 6, 0 failures |
| `FullRecoveryScenarioIT` (targeted gate) | 1 test, 0 failures, 73 seconds |
| Two earlier attempts to format with the container failed on lint errors that I had introduced (a character literal and a string literal with a real line break from a script that rewrote files); fixed. A first background run was cut short because its shell exited; it was started again. Neither counts as a result | |
| **Full gate** (`docker compose down`, then `docker compose run --rm test`, no filter) | `BUILD SUCCESS` in 16 minutes 34 seconds. Unit tests: money 18, platform 91, wallet 15, ledger 19, transactions 79, reconciliation 90, recovery control 119; integration tests: recovery control 184, architecture 120, financial kernel 365; 0 failures, 0 errors, 0 skipped. Spotless, Checkstyle and SpotBugs passed in every module |

Mutation proof (each applied to the source, the tests run with `-Dmaven.test.failure.ignore=true`, the file restored from a copy
and compared with `cmp`; the mutations of the first run were applied together and attributed by the tests that failed):

| Mutation | Result |
|---|---|
| `requiredScopes()` no longer includes the expected scopes (a declaration replaces them) | `ExpectedScopesIT`: 8 of 11 failed (runs of expected scopes refused `SCOPE_UNEXPECTED`; the incident could not be frozen); `EvidenceSetTest.aDeclarationOnlyAddsToTheScopesThatTheManifestStatesAndNeverRemovesOne` failed |
| The digest check of `ExpectedScopes` removed | `ExpectedScopesTest.aTamperedScopeListOrDigestIsRefusedByTheControlPlane` failed, and `ExpectedScopesIT.aTamperedThirdManifestIsRefusedAtRegistrationAndNothingIsKept` (a tampered manifest was kept `PENDING` instead of refused) |
| `coverage()` returns `VERIFIED_FROM_MANIFEST` without requiring every scope-stating service to be restored | `EvidenceSetTest.aServiceThatSurvivesTheRestore...` and `ExpectedScopesIT.aSurvivingServiceKeepsScopes...` failed |
| A required scope with no run is skipped instead of `SCOPE_NOT_EXAMINED` | `EvidenceSetTest.everyDeclaredScopeNeedsANewestRun...`, `RecoveryIncidentTest.aDeclaredScopeListIsKept...` and `ScopeCoverageIT.everyDeclaredScopeNeedsARun...` failed |
| The `expected-scopes=` and `coverage=` lines always written | `EvidenceSetTest` (three document tests), `ExpectedScopesIT.aSecondManifestAloneKeepsTheBehaviorAndTheDocumentOfBefore` and `ScopeCoverageIT` (the undeclared case) failed: the document of an incident that no third manifest touches is no longer byte for byte as before |
| The floor of checkpoint zero removed (a restore of nothing ignores the newest third manifest) | `RecoveryIncidentTest.aRestoreTakesItsExpectedScopesFrom...` and `ExpectedScopesIT` (`checkpointZeroHasTheFloor...`, `aFloorThatStatesNoScopeNeedsNoRun`) failed. My first attempt applied nothing (the formatter had moved the line that the script searched for) and is not counted |
| `DrillBackup.verify` (the Java port of the verifier) no longer compares the recomputed scopes with the manifest | `FullRecoveryScenarioIT` failed at the forged scope list ("Expecting code to raise a throwable"), after 47 seconds |

Not mutated: `scripts/dr/verify-backup.sh` and `backup-coordinated.sh` themselves (they run only in the image gate and cannot be
run by the container tests), and the migration constraint `valid_expected_scopes` (its function is tested directly and the
guard trigger by a write after the declaration).

Not covered, and not claimed (N3 stays open and is a production blocker):

- **Live inventories of the services are not built.** No Wallet, Ledger or Transactions endpoint lists the scopes that the
  service holds now; Reconciliation relays none; `ebenyra-recovery-scope-inventory/1`, `SCOPE_INVENTORY_MISSING` and the rule
  that a missing inventory makes an incident ineligible do not exist. The design is recorded in ADR-022 as the next slice.
  Consequently: a scope that exists only in a service that survived the restore, or that was created after the checkpoint, is
  seen only if the operator lists it; a scope that appears between the declaration and eligibility is refused when run
  (`SCOPE_UNEXPECTED`) and is not noticed; and "a restore where surviving services contain scopes absent from the backup" is
  documented, with the coverage downgraded to `DECLARED_ONLY` or `UNKNOWN_LEGACY`, not resolved.
- The restore of Transactions alone in the drill therefore ends with `coverage=DECLARED_ONLY` and not `VERIFIED_FROM_MANIFEST`.
  No test restores all three scope-stating services through the drill; `VERIFIED_FROM_MANIFEST` is shown by `ExpectedScopesIT` with
  synthetic evidence (a restore of ledger, wallet and transactions declared at the control plane), not by a real restore of the
  three databases.
- `scripts/dr/verify-backup.sh` shares `scopes.sql` and `lib.sh` with the backup job: independent in procedure, not in code. The
  Java port that the drill runs is a second implementation of the loop but reads the same `scopes.sql`.
- A forged scope list that is consistent in itself is kept pending by the control plane (it reads no dump) and is caught only
  by the verifier. Nothing prevents a registrar from asking an operator to declare a checkpoint that was never verified, except
  that registration needs a verifier's attestation to give it a sequence.
- `scopes.sql` lists tables by hand. A table that states a tenant and a book and is not listed hides its scopes. No schema
  check compares the list with the catalogs.
- A second manifest states nothing, and an incident that restores one with no third manifest registered is `UNKNOWN_LEGACY`,
  exactly as before this slice.
- The 200-scope limit (manifest, declaration, check) is a provisional technical limit and not an owner decision. A deployment
  with more scopes cannot produce a manifest.
- The shell scripts ran only in the image gate (below) and in one stubbed shell test of `dr_scopes`; no mutation was applied to them.
  `restore-coordinated.sh` ran in the drill as before, on a third manifest.

Image gate (`sh scripts/check-images.sh`, because `scripts/dr` changed), run twice:

| Run | Result |
|---|---|
| First | Exit 1 at the drill: `DR FAILURE: the set was not verified: HTTP/1.1 404`. The backup, the registration, the refusal of another report, of a changed dump and of a changed scope list all passed, and the verifier's own recomputation of every fact and of the scopes agreed; then the call to the control plane used a wrong path. Cause: `dr_scopes` assigned a variable named `digest`, which `verify-backup.sh` also uses for the digest of its manifest, so the URL named the digest of the last scope list. A shell function shares its variables with the script that sources it. Fixed by prefixing every variable of `dr_scopes` with `sc_`, and checked with a stubbed shell test that the caller's `digest` survives and that the union digest equals an independent `sha256sum` of the sorted lines |
| Second (after the fix) | Exit 0, "Image gate passed.": the drill's backup wrote an `ebenyra-backup/3` manifest, the verifier refused a manifest with another scope list (reason checked), verified the genuine set by restoring and recomputing it, registering and verifying it again changed nothing, and a restore of Transactions was checked against the manifest first. I did not time it. In the first run the sandbox containers used 37 to 467 MiB each (Grafana at 467 of its 512 MiB limit, a possible pre-existing pressure that I did not investigate) and host free memory was 8.4 GB; memory was not sampled in the second run |

### S-LIFT governed quarantine lift (ADR-021; 2026-12-09, synthetic data)

What was built is described in [ADR-021](../adr/ADR-021-governed-quarantine-lift.md) (as built) and the runbook
([Governed lift of a quarantine](../operations/disaster-recovery.md#governed-lift-of-a-quarantine)). This section records
how it was recovered and what the runs showed.

**Recovery of an interrupted slice.** An implementer agent wrote the slice and stalled; the working tree (29 modified and 24
untracked files on top of `c35d792`) was kept, and a local stash `backup/quarantine-lift-before-session-restart` that equals
it exactly (tracked diff empty, the 24 untracked files byte identical) was kept as a backup and never dropped. The agent had
mutated eight guard sites in seven files to prove that tests notice (the distinct principal in `LiftVerifier`, the `LIFT`
admission in `FenceLease`, the intent hash in `Quarantine`, the `PASSED` basis and `requireEveryLiftApplied()` in
`EvidenceSet`, the binding in `ApprovalPolicy`, the `SUCCEEDED`/`DONE` check of the `V13` trigger and the nonce replay in
`LiftService`). **Restoration was verified independently:** each of the seven files is byte identical to the copy that the
agent saved before mutating, each original guard text is present, and no `if (false`, `IF false` or `case LIFT -> true` remains in the
sources. The mutation record: the two database and integration mutants (trigger check, nonce replay) were caught
(`QuarantineLiftIT` 1 of 18 and `QuarantineLiftDatabaseIT` 1 of 9 failed) and the `FenceLease` mutant failed
`FenceLeaseAdmissionTest` (2 of 2); the per-mutant record of the other unit-level edits was lost with the agent's session and
is **not claimed**. The "full gate failure" that the agent last looked at was a log from before commit `cd828bf`, not a run
of this tree; no full gate had run on the lift before this section.

**Focused runs of the unmutated tree** (container, one at a time):

| Run | Result |
|---|---|
| `LiftVerifierTest` 10, `FenceLeaseAdmissionTest` 2, `QuarantineLiftServiceTest` 13, `EvidenceSetTest` 52, `LiftPolicyTest` 9, `QuarantineLiftIT` 18 | all passed |
| `QuarantineLiftDatabaseIT` 9, `QuarantineLiftEndToEndIT` 1 (82 to 89 s) | all passed. The end to end test is the first run of the lift against the real control plane and the real services |
| Architecture tests (`ProductionArchitectureTest` 75) | **1 failed first**: `LiftService` (application layer) read `StandardCharsets.UTF_8`. Fixed by `LiftStatements.Request.text()` in the platform library; 75 of 75 passed afterwards. No exclusion was added |
| First attempt of the commit gate | **Failed** at `ControlDatabaseIT.theRuntimeRoleHasOnlyTheListedPrivileges` (1 of 202 in recovery-control): the migration V15 grants the runtime role `UPDATE (applied_digest, applied_log_seq)` on `lift_authorization`, which the test lists table by table. The grant is the design (an authorization changes once, by being stated as applied, and a trigger refuses anything else), so the test now lists the table and asserts those two columns exactly. `ControlDatabaseIT` 31 and `ControlRolesIT` 6 pass |
| `FullRecoveryScenarioIT` (drill) with step 15 | passed (98 s). Two failures on the way, both fixed in the test: a duplicate variable name, and `SCOPE_NOT_EXAMINED` at the freeze of the later incident (the manifest states two scopes, so the later incident needs a counting run of each: the control plane was right and the test ran one) |

**Drill step 11 and step 15.** Step 11 stays a real refusal in the first incident (`LIFT_BASIS_NOT_PASSED`: the forgotten
deposit cannot complete while intake is closed). Step 15 is new: the client retries the forgotten deposit, a second incident
declares nothing restored, reconciles, and a recovery run of each scope passes; the operator requests the lift, the two
authority keys approve it, the control plane authorizes it, Transactions verifies and records it, the quarantine reads
`LIFTED`, the quarantine row, balances, hold, freeze and operation counts are unchanged, the key still refuses another
payload, and the second incident is frozen and reopened. The shared steps (`LaterIncident`) are used by the drill and by
`QuarantineLiftEndToEndIT`, so the two cannot drift. A failure to freeze now reports the last answer of the control plane.

**Not proven here, and not claimed:** custody and signing of the authority keys (file keys of the bootstrap program), a lift
of a quarantine that a later restore of Transactions removed (carry-forward gap), `REVERSED` reservations, a metric or alert
on a lift, behaviour under load, and any production property. G3 and G6 remain pending.

### S-SCHEDULE scheduled routine reconciliation (ADR-025; 2026-12-09, synthetic data)

Built as [ADR-025](../adr/ADR-025-scheduled-routine-reconciliation.md) states: off by default, explicit scopes, one sweep at a time by a
row lease with a fencing sequence (migration V12), never a recovery run (architecture rule with a controlled violation), a schedule
principal with the one permission `reconciliation:run:routine`, metrics and two alerts.

| Run | Result |
|---|---|
| `RoutineSweepServiceTest` (17), `ProductionArchitectureTest` (80), `RuleDetectionTest` (46) | the first run failed one test, `noSourceDirectoryIsAnEmptyLayer`, because I left an empty directory in `recovery-control` while moving files (not because of the new rule). After removing it the schedule rule and its fixtures pass |
| `RoutineSweepIT` (7), `DatabasePrivilegesIT` (19), `ReconciliationIT` (16) | all passed: eight concurrent starts give one sweep; an expired lease is taken over and the stale holder writes nothing; the database refuses what the store would not do; the schedule runs the listed scope as routine reconciliation and starts no recovery run; a fenced service runs no sweep and resumes when it opens; an instance abandons an expired sweep at startup; off, or on with no scope, it does not start |

Not proven here: several instances in several processes, load, and any claim that a routine run notices an undeclared restore.

### S-ANCHOR independent anchor of control head commitments (ADR-023; 2026-12-09, synthetic data)

Built as [ADR-023](../adr/ADR-023-watermark-trust-anchor.md) states, **with a sandbox file adapter that is not an independent failure
domain and not write-once**. Off by default. No claim of arbitrary rollback detection is made; where no independent anchor is deployed a
restore of the control plane and a rollback of the whole stack are not detected. M3 (sticky regression, no clearing) is covered by the
existing `WatermarkRegressionIT`, which passed in the gate of the lift commit.

| Run | Result |
|---|---|
| `AnchorServiceTest` (12), `SandboxFileHeadAnchorTest` (9), `ProductionArchitectureTest` (80) | passed after four fixes of my own: a checkstyle empty block, a non-public platform helper that I used, two javac lock warnings, and SpotBugs reports on the new classes (the class is now final and the shared collaborators are listed in the exclusion file with their rationale) |
| `ControlPlaneRollbackIT` (7) and `RealControlPlaneIT` (1) | passed (the first compile failed on a `double` that checkstyle bans; replaced by `long`): a lease commits the log position; a control plane database replaced by an earlier snapshot is detected and refuses every lease, stickily, appending nothing; a shrunk anchor and an altered chain stop every lease; an outage is not a rollback and leases other than an opening continue; a crash between the local commit and the append is anchored at the next lease; with no anchor the control plane says so |

Not proven: the refusal of an `OPEN` lease when the anchor is down is proven only at unit level (`AnchorServiceTest`), because the head
reaches the open phase only through a full recovery with the four services. Not built: the anchor sequence in the lease, the governed
re-anchor, a production anchor.

### Findings status against code and test evidence (2026-12-09, after commit a587dfa)

Each row is backed by results of the full local gate that passed on commit `a587dfa` (per-class counts from its log) and, for the two timing
tests, by three further isolated runs. Nothing here is a G3 approval.

| Finding | Status | Evidence |
|---|---|---|
| H1 checkpoint with an unfinished operation (ADR-024) | Resolved at development level; D1 to D5 still open for the owner | `UnfinishedResolutionIT` 17, `RealUnfinishedOperationIT` 2, `FullRecoveryScenarioIT` 1 (original checkpoint recovered), all passed |
| V9 `SECURITY DEFINER` trigger | Replaced by finding slots (V11); no function runs with its owner's rights | `FindingSlotIT` 11, `BoundedEvidenceIT` 14, `DatabasePrivilegesIT` 19 (catalog check) passed |
| Database role separation | Built and tested with the real roles; not a defence against a process that holds more than one credential | `DatabasePrivilegesIT` 19, `ControlRolesIT` 6 passed |
| M3 sticky regression, no clear endpoint | Built | `WatermarkRegressionIT` passed |
| ADR-021 lift | Built, see S-LIFT | `QuarantineLift*IT`, drill step 15 |
| ADR-022 option 2 expected scopes | Built; N3 stays a production blocker | `ExpectedScopesIT`, `ScopeCoverageIT` |
| Scheduled reconciliation | Built, see S-SCHEDULE | `RoutineSweepIT` 7 |
| ADR-023 anchor | Built with a sandbox adapter only, see S-ANCHOR; no independent anchor | `ControlPlaneRollbackIT` 7 |
| Intermittent `FenceRaceIT.stepOutcomeRecordedWhileFenced` and `RecoveryFenceIT.controlPlaneUnavailableFencesAfterTtl` | The state-based waits of commit `cd828bf` are in place; no failure in the gate or in three isolated runs of both classes (6 and 18 tests, 3 of 3 green). Three green runs show no failure, not that the race is impossible | gate log; runs `flake1` to `flake3` |

### Independent Opus review of c35d792..a587dfa (2026-12-09, static, read only, not a financial approval)

Result: no Critical and no High finding. Two Medium and four Low, all verified by reading the code, and the claims it called overstated.

| Finding | Action |
|---|---|
| M1 two instances could sweep at once with the defaults (the lease was renewed per scope, and three attempts plus pauses outlast it) | Fixed: the lease is renewed before every attempt, start refuses a lease that does not outlast two attempts and the longest pause, the default is 25 minutes; two tests. The overlap of a retry with a cancelled attempt in one instance is documented, not removed |
| M2 the sandbox anchor could be turned on with no acknowledgement | Fixed: `sandbox-acknowledged=true` is required, the enabled gauge carries `adapter="sandbox"` |
| L1 gate row not the first statement in the lift service transaction; L2 status read not scoped; L3 circular permission check and admission checked per attempt | Documented as known limits (ADR-021, ADR-025); not changed |
| L4 the anchor ignored the environment and deployment of commitments | Fixed: another identity is `FORK_DETECTED`; one test |
| Overstated claims (revocation seen by Transactions, the database proving the basis run, `run/2` wording, overlap protection, dates) | Corrected in ADR-021, ADR-025, ADR-023 and the runbook; dates are 2026-12-09 |

### Final correction: the scope of the quarantine status read (2026-12-10, synthetic data)

`GET /v1/money/restore/quarantines/{findingId}` took no scope, so any holder of `money:recovery:read` could read the status of a quarantine
of any tenant and book by its finding identifier. It now takes `tenantId` and `bookId` (required), the credential must cover them, and
the scope of the quarantine is taken from authoritative data: the recorded lift, otherwise the scope of the expected operation. Another
tenant or book, and an unknown finding, give the same 404; when no scope can be established (the expected operation is not in the
database) nobody reads it through the API, because the platform refuses a credential that covers every scope and holds the read permission. The identifier is not an authorization.

### Independent review of 4ead976 and of the final correction (2026-12-10, static, read only, not a financial approval)

No Critical and no High finding; the correction of the status read and the previous review fixes were verified sound by reading. Findings and action:

| Finding | Action |
|---|---|
| Medium: `money:restore:lift` and `money:restore:quarantine` could be held by a credential that covers every scope (the proof still had to match the scope, so no lift across scopes was possible) | Fixed: both permissions now require explicit scopes at startup, like the recovery permissions; `GovernanceIT` checks that the service refuses to start (14 passed) |
| Low: the status read did not check the format of the finding id | Fixed |
| Low: a lease under one second became 0 in the database | Fixed: the lease is sent in milliseconds |
| Low: no tests for bad sweep settings, for the anchor without acknowledgement, or for the lease per attempt | Added `SweepPropertiesTest` (3), `AnchorPropertiesTest` (3); the lease per attempt was added in the previous round |
| Low: ADR-021 named a permission that does not exist (`money:restore:read`); "answered alike" is true of the status code, not of the time | Corrected; recorded in [release-blockers.md](release-blockers.md) |

## Local quality infrastructure: exit 141 on push (2026-12-12, maintenance, no production code)

Incident: pushing `docs/modular-architecture-standard`, the pre-push hook printed `Image gate passed.` and `git push` exited 141
with nothing published (the same had happened with PR #5). Cause, reproduced with a test double for ssh: Git opens the connection
before it runs pre-push, the 15 to 20 minute hook leaves it idle, a dropped session then ends Git with SIGPIPE on its first write.
The real server-side timeout was not measured. Repair: `scripts/push-checked.sh` (`.ps1` wrapper) runs both gates first, records
checksummed evidence for the exact commit and tree outside tracked content, then pushes that commit; `.githooks/pre-push` only
verifies the evidence, a clean tree and that the pushed ref is the checked-out HEAD on a branch. No gate step was removed; `check-local.sh` gained the hook regression suite and the hook checks.
Details, commands and limits: [local-quality.md](../engineering/local-quality.md#checked-publication-and-the-exit-141-incident).

| Item | Result |
|---|---|
| `sh tests/hooks/run.sh`, Windows (Git for Windows 2.43, Git Bash) | 167 passed, 0 failed |
| `sh tests/hooks/run-linux.sh` (pinned Alpine container, BusyBox ash, Git 2.56.1) | 167 passed, 0 failed |
| Independent review (architect, security-reviewer), read only | No critical or high finding. Fixed: lock race, destination refs other than branches, untracked files hidden by configuration, over-long evidence time, remote argument starting with `-`, timing margins of the tests, overstated documentation. Reverted: an edit of the constitution (outside its amendment procedure). Open: an interruption does not stop containers started by a gate (removed by the next run); the gates validate the live worktree |

Second independent review (architect and security-reviewer, fresh, read only, exact commit `9dfd65b`): no critical and no high
finding. Fixed afterwards: files hidden from `git status` (assume-unchanged, skip-worktree, sparse) are refused; `COMPOSE_*`
variables, compose override files and a `.env` that sets `COMPOSE_*` are refused before the gates run; the evidence file is checked
byte for byte; an empty lock gets 3 seconds before it is reclaimed and a failed pid write is an error; `pull-checked.sh` counts
untracked files like the push path; hooks are syntax-checked and must be committed as mode 100755; tests that could pass without
proving their label were made specific (reasons asserted, global Git configuration isolated, the closed-output case now starts the gate,
an interruption case with a grandchild process). Documented, not changed: the gates read the live worktree (an exact-commit snapshot
needs its own approval, trade-offs in local-quality.md), interrupted gates leave containers for the next run, the lock does not cover
other clones or direct gate runs, the cleanup label of `check-local.sh` is the directory name, the evidence proves script exit codes for
a commit and not image digests or scanner state.

Owner review of PR #7 (2026-12-12) found a fail-open pattern, `[ -z "$(git status --porcelain ...)" ]`, which reads a failed `git status`
with empty output as a clean worktree (reproduced by the owner with a corrupted index: the hook reached the evidence check and the push
succeeded). Corrected for the same class everywhere: the exit code is read separately from the output in pre-push, push-checked (before,
after validation and on evidence reuse), `pull-checked.sh`, `pre-commit`, `qe_hidden_changes`, and the file listings of `check-local.sh`
and `check-dockerfiles.sh`. push-checked now refuses, instead of warning, when the pre-push hook is not installed and usable. The suite grew
from 167 to 226 assertions (injected `git status` and `git ls-files` failures with empty stdout, corrupted index, failures before and after
validation and with reusable evidence, missing, misconfigured and non-executable hooks); the earlier 167 are retained.
