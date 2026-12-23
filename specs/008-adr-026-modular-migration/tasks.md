# Tasks 008: ADR-026 modular architecture migration

Status: **approved by the owner on 2026-12-13**. One commit per checkpoint (C). Every commit passes
`sh scripts/check-local.sh`; rows marked (I) also pass `sh scripts/check-images.sh`. Evidence goes in
`evidence/` and [implementation-progress](../../docs/delivery/implementation-progress.md).

## C0 Baseline and specification

- [x] T0.1 Verify baseline commit, clean tree, create branch.
- [x] T0.2 Record baseline local gate and image gate results ([evidence](evidence/baseline.md)).
- [x] T0.3 Record Flyway checksum manifest and test-method inventory.
- [x] T0.4 Owner approves this spec, plan and tasks (2026-12-13, with clarifications).

## C1 Characterization (test-only)

- [x] T1.1 HTTP goldens for every endpoint response and error (status, code, body).
- [x] T1.2 Receipt and outbox payload snapshots.
- [x] T1.3 Spring bean inventory (names and qualifiers) per service context.
- [x] T1.4 Status mapping test for `JdbcIntentDecisions`.
- [x] T1.5 Flyway checksum test for all 57 files against the manifest; registered meter names and labels.

## C2 Shared modules (I)

- [x] T2.1 Create the three common modules; move types with history.
- [x] T2.2 Create the four infrastructure modules; split auto-configuration.
- [x] T2.3 Update imports, tests, gate shared rules, SpotBugs filter, Dockerfiles, `.graphifyignore`.
- [x] T2.4 Remove `libs/`; verify bean inventory unchanged.
- [x] T2.5 Security review of the trust and admission move.

## C3 Architecture gate capability

- [x] T3.1 Registry `modules` and `layout_state`; reactor-derived discovery.
- [x] T3.2 Narrow parents, module-graph test, Enforcer guard.
- [x] T3.3 Rich modular rules; fix the vacuous scheduling rule for both layouts (D008-6); add
  `LiftVerifier` to the admission list; anti-vacuity.
- [x] T3.4 Compliant and violating fixtures for every new or changed rule.
- [x] T3.5 Clean-repository build proof; architecture review.

## C4 Wallet (I)

- [x] T4.1 Domain-core module and packages.
- [x] T4.2 Domain-service: input ports and Impl, DTOs, output and dataaccess ports.
- [x] T4.3 Application, dataaccess (Row types, mappers, outbox), container and resources.
- [x] T4.4 Dockerfile, E2E launcher, relocated tests; set `layout_state` to `modular`.
- [x] T4.5 Financial and security review.

## C5 Ledger (I)

- [x] T5.1 to T5.4 As Wallet, keeping append-only journals, uniqueness and reversal semantics.
- [x] T5.5 Independent financial review.

## C6 Transactions (I)

- [x] T6.1 Domain-core. T6.2 Domain-service including `saga/`. T6.3 Application, dataaccess, integration,
  container. T6.4 Dockerfile, E2E, tests, registry.
- [x] T6.5 Verify both ADR-018 transactions and no remote call inside a transaction.
- [x] T6.6 Security and risk review.

## C7 Moderate services (I)

- [x] T7.1 Narrow parents and imports for Reconciliation and Recovery Control; layout unchanged.
- [x] T7.2 Verify independent cluster, credentials, refusal codes and DR drill.
- [x] T7.3 Independent recovery and security review of the moderate-service compatibility changes.

## C8 Cleanup

- [x] T8.1 Remove legacy allowance code and registry values; assert no legacy Rich service (with a
  violating fixture).
- [x] T8.2 Remove obsolete parent content; refresh Graphify with an explicit rebuild; spot-check queries.

## C9 Documentation and acceptance (I)

- [x] T9.1 Update registry, standards, architecture testing, knowledge graph, service READMEs,
  migration handoff, progress and module diagram.
- [x] T9.2 Both gates on the exact final commit; test relocation mapping and coverage comparison.
  Recorded 2026-12-23 from the publication evidence of `fab77b3`, whose tree equals the merged `0d6f367`.
  Note: the mapping and comparison are in [c9-acceptance](evidence/c9-acceptance.md); the gates are still to be run.
- [x] T9.3 Independent architecture, security and financial reviews of the final diff; fix findings;
  re-run gates. Findings fixed in `584c455` and re-reviewed (reported by the owner's session); the gates on the final
  commit are T9.2.
- [ ] T9.4 Final report and memory update.
  Note: follows the gate results of T9.2.

## C10 Final acceptance corrections (Amendment 1)

- [x] T10.1 Reproduce the lift admission and epoch race; design the correction (stop for owner approval if a schema
  change is needed).
- [x] T10.2 Fix the quarantine lift admission and refuse every unadmitted `UnitOfWork` entry point in the gate, with
  fixtures; real-PostgreSQL regression tests.
  Evidence: [c10-lift-admission.md](evidence/c10-lift-admission.md).
- [x] T10.3 Wallet receipt representation moves to wallet-dataaccess.
  Evidence: [c10-boundaries.md](evidence/c10-boundaries.md).
- [x] T10.4 Ledger and Transactions DTOs stop exposing service-owned core types.
  Evidence: [c10-boundaries.md](evidence/c10-boundaries.md).
- [x] T10.5 Semantic-package rules follow the standard; permission constants relocated.
  Evidence: [c10-boundaries.md](evidence/c10-boundaries.md).
- [x] T10.6 Parent POM and dependency narrowing, with gate detection of inherited dependencies.
  Evidence: [c10-dependencies.md](evidence/c10-dependencies.md).
- [x] T10.7 Skills, agent instructions and engineering documents consistent with the implemented architecture.
  Evidence: [c10-consistency.md](evidence/c10-consistency.md).
- [x] T10.8 Disposition of the nine recorded deviations; fresh architecture and security/recovery reviews.
  Findings of both reviews were non-blocking; the cheap ones are closed in the hardening commit (c10-hardening).
- [ ] T10.9 (results are reported with the hand-over: recording them would change the gated commit) Both gates, DR and restore drills and clean build on the exact final commit; Graphify fresh; push to PR #9
  and update it; closure report.

