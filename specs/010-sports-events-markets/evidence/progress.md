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

### C1 independent review (architect, static) and dispositions

All fixed: D1 the receipt keeps the answer, so a repeat returns it; D2 parent, sport and listed members are locked in
share mode and a season checks its sport; D3 the request hash is a field-by-field encoding including the reason;
D4 API views and a `definition_format` column (definitions remain the validated stored document); D5 an active
participant keeps its type; D6 `CatalogRulesTest` (4) and tenant isolation tests; D7 facts on archive, causation,
trace and payload hash columns; D8 drafts are bounded; D9 composite same-tenant parent key. Consumer rules for S07 and
S10 are in `c0-baseline.md`. Targeted run: `CatalogRulesTest` 4, `SportsCatalogIT` 14, architecture gate, all passed.
The initial migration changed before any deployment; its hash in `flyway-sha256.txt` was updated. These fixes were not
re-reviewed; the C5 reviews cover them.

#### Gate run with one intermittent failure (pre-existing test)

The first gate run of the review-fix commit failed with 415 tests, 1 error:
`ControlPlaneRollbackIT.theControlPlaneCommitsWhereItIsWhenItGivesALease`, `OverlappingFileLockException` at
`SandboxFileHeadAnchor.latest` (the test reads the anchor file in the JVM where the control plane can hold its lock).
The commit touches no recovery, financial or shared code; the test passed in the two earlier full runs. It was not
changed, skipped or excluded: the gate was run once more. Log: `.artifacts/spec010/c1-fix-commit-flake.log`.
Registered for the owner; out of the scope of Spec 010.

## C2 — S07 event-lifecycle (2026-12-23)

- C1 closed: `f37b38a` and the review fixes `0401637`; full gate passed (415 financial end-to-end, 14 catalog).
- `services/event-lifecycle` (Rich modules, JdbcClient), contract in `contracts/event-lifecycle.md`.
- Targeted run: architecture 438, catalog 14, `EventLifecycleIT` 11, all passed. Registered: executables 6 -> 7,
  second new migration, materialized Rich list now includes `event-lifecycle`.
- Query plans on 200,000 synthetic rows: LIVE, LIVE by sport and by competition, UPCOMING by season with range and
  cursor, and ALL each use their index, index-only, without a sort (`.artifacts/spec010/c2-plans.txt`). Cost
  estimates only; no performance claim.
- "Restart" evidence is a service restart against the same database; restore of the database is C5.
- C2 committed as `6fec60a`; full gate passed (438 architecture, 415 financial end-to-end, 25 catalog).
- Independent architecture review of C2 (static): no defect in the state machine, locking, cycles, atomicity, tenant
  scope or catalog validation. Dispositions:
  - F1 blank filter widened a list (also in S06 parameters): fixed in both, with a test per parameter.
  - F2 link direction missing from the fact: fixed (`sourceEventId`, `targetEventId`).
  - F3 `recorded_at` before `occurred_at`: fixed (`clock_timestamp()`, one instant per command).
  - F4 unbounded history: fixed (paged by revision).
  - F5 stored links have no read endpoint: accepted limit, stated in the contract.
  - F6 extreme times and cursors answered 500: fixed (bounded, 400).
  - F7 `payload_hash` not checkable against `jsonb`: fixed in S06 and S07 (`payload` is `json`).
  - Added tests: replay of status, schedule and link commands; cross-tenant read, history and status.
  - The initial migrations changed before any release; the hash manifest was updated.
- T207 database restore stays open until the restore drill of C5.
- Query plans were taken for the key columns only, not the joined statement, and filters by sport, competition or
  season without a status do not get index order. No performance claim.
- Targeted run after the fixes: architecture 438, catalog 27, all passed (`.artifacts/spec010/c2-fix-it.log`).
- Review fixes committed as `048de3e`; full gate passed (438, 415, 27).

## C3 — S10 market-catalog

- `services/market-catalog` (Rich modules, ORM-first with JDBC for receipts, facts and the template search), contract in
  `contracts/market-catalog.md`. Registered: executables 7 -> 8, third new migration, materialized Rich list.
- Targeted run: architecture 469, catalog 38 (`MarketCatalogIT` 11), all passed (`.artifacts/spec010/c3-it.log`).
- Corrections before that run: static analysis (port and mapper method names that read as mutators) and four
  architecture violations (helper without a port, transaction check outside the adapter, annotation on the entry point,
  empty holder class). The code changed; no rule did.
- C3 committed as `88030f5`; full gate passed (469 architecture, 415 financial end-to-end, 38 catalog).
- Independent architecture review of C3 (static): no cross-tenant leak, lock-order deadlock or stale read found.
  Dispositions:
  - B1 several measures under one identity, B2 a measure without periods allowed in any period: fixed.
  - B3 a lost race answered `MARKET_ALREADY_EXISTS` for another meaning: fixed.
  - B4 missing evidence (revisions, key reuse, archive race, rollback, lock timeout, reader, owner answers): tests added.
  - N1 lock timeout as 500, N2 inputs as 500, N3 subject and unit ignored, N4 incomplete owner answers, N5 selection
    trigger, N8 template fact without content, N9 list queries: fixed (the template list still reads per revision).
  - N6 truncate protection added; the missing revision foreign keys and grant limits are accepted, as in S06.
  - N7 and the owner decisions (identities that cannot be redefined, fixtures pinned to an old sport revision, a
    signed line without a side, no list of market types): stated as limits in the contract.

## C4 — workflow and Live Now

- `GameWorkflowIT`: soccer, basketball, tennis and American football over the three real services, each with an
  invalid counterpart, and the Argentina vs Germany case. Targeted run: architecture 469, catalog 52, all passed
  (`.artifacts/spec010/c4-it.log`).
- C4 committed as `5bb7e83`; full gate passed (469 architecture, 415 financial end-to-end, 52 catalog).

## C5 — delivery

- Sandbox: `catalog-postgres` with its own networks and volume, the three services, Prometheus 5 -> 8 targets. Image
  gate: eight services, `scripts/catalog-smoke.sh`, SIGTERM, scan and SBOM. Passed on the first run
  (`.artifacts/spec010/c5-images.log`); Docker had about 9.7 GiB.
- Restore: each catalog database dumped, dropped and restored with identical table fingerprints and trigger counts;
  history, live list, market and replayed commands answered as before. This closes the restore part of T207 and T403.
- Audit (T501): reactor, registry, architecture tests, Dockerfiles, Compose, Prometheus, scan and SBOM cover the three
  services. The Grafana service dashboard selects any scraped service; no catalog-specific panel or alert was added.
- Docs: runbook and handoff in `docs/operations/sports-events-markets.md`, service cards, implementation progress.
- Next exact task: T504 (three independent reviews), then the gates on the final HEAD.
- C5 committed as `c5781b6`; full gate passed.

## T504 — final independent reviews (architect, security-reviewer, operator-reviewer)

Read-only reviews of the C5 tree. Fixed, with tests: optional specifier that left the measure open (architecture F1);
unit without a statistic (F2); no market history (operator B1: `market_revision` and `/history`); types and draft
templates not listable (B2); missing S06 contract (B3); superseded-revision, read-only-write and derived-identity
evidence (A03, A12, A21); NUL giving 500 in S06/S07 (security L1); total size of a catalog definition (M1, part);
receipts answered once and truncate protection (F7/L7); log scan after catalog traffic (F3/L6); runbook correction
guide and failure table (N1, N2, N7). Targeted run: architecture 469, catalog 54, all passed
(`.artifacts/spec010/fin-it.log`). These fixes were not reviewed again.

Recorded, not fixed:

- Request body and owner response size limits: platform change outside this scope, registered as RB-15.
- Idempotency key space per tenant, book-scoped writers on tenant data, one token for two owners, shared
  observability network, refusals without identifiers, no audit read of definitions, no name in lists, event links
  not readable: stated in contracts or runbook (N6 in the S07 contract).
- F4: the drain check of the catalog services can be satisfied by the stop inside the restore exercise; the exit code
  check is current. F5: restore does not prove new writes. A19: recorded plans cover key columns only.
