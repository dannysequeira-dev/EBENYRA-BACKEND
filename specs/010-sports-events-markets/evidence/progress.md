# Spec 010 progress journal

## C0 — baseline (2026-12-23)

- Base `cc8d6dd`, branch `feat/spec-010-sports-events-markets`. Evidence: `c0-baseline.md`.
- Done: T001, T002, T004. T003 done as a review; its exit is open on finding F1.
- Commands: `RecoveryEpochBindingIT` against two guard mutants (both `rc=1`, as expected). Both gates run by the
  pre-commit hook for the local part only; the image gate was not run at C0.
- **Stopped before C1:** owner decision on F1 (fix first, or defer and proceed).
- Next exact task after the decision: T101 (register S06 `sports-catalog`), per the API sketch in `c0-baseline.md`.

## F1 — recovery-run epoch binding (2026-12-23)

- Owner approved "Option 2" (record: `specs/009-recovery-admission-hardening/scope.md`). Separate commit.
- Trace: `recordedFreezeSequence` is the highest sequence since the last baseline, so a delayed obsolete baseline could
  replace a higher sequence recorded later and hide a later lost freeze (`FREEZE_REGRESSION` not raised). Only recovery
  runs set a baseline. A non-baseline record can only raise the expectation.
- Fix: recovery writes bound to the admitted incident and epoch; obsolete run ends FAILED, no digest, nothing stated.
- Evidence: `RecoveryRunEpochBindingIT` 5/5 with the fix; 4 of 5 fail on `5c3a356` (the routine-run guard passes there).
  `RecoveryEpochBindingIT`, `RecoveryEvidenceIT`, `HttpContractCharacterizationIT`, `FullRecoveryScenarioIT` passed.
  Logs `.artifacts/spec010/f1-*.log`. `RecoveryEvidenceIT` now uses the lease's incident instead of a random one.
- Review: security-reviewer on the first diff; both blocking test findings fixed; accepted limits in
  `docs/delivery/release-blockers.md`. The follow-up test and documentation edits were not re-reviewed.
- Next exact task: T101.

## C1 — S06 sports-catalog (2026-12-23)

- F1 committed as `e72873c`; its full local gate passed (415 end-to-end tests, 0 failures, 0 skipped). T003 closed.
- `services/sports-catalog`: light-DDD package layout, JPA for entries and revisions, JdbcClient for receipts and the
  outbox on the same transaction, `V1__catalog.sql`, internal API `/internal/v1/catalog/{kind}`.
- Facts: `SportRegistered`, `CatalogSchemaUpdated`, `CompetitionPublished`, `ParticipantChanged`. Seasons emit none.
- Participant merge (`MergeDuplicateParticipant` in the card) is not implemented: SC-01 excludes it.
- Tests: new `tests/catalog-e2e` (`SportsCatalogIT`, 9 passed; includes hybrid rollback and concurrency); architecture
  gate passed with the new service (executables 5 -> 6). `tests/catalog-e2e` descriptor added to the six Dockerfiles.
- Deferred to C5: image build and gate coverage, sandbox Compose, restore drill.
- Next exact task: T201.
