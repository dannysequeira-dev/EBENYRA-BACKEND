# Release-gate register: what stands between the development foundation and any real funds

Single list of what is open. It does not replace the gates of [release-gates.md](release-gates.md): **G3 (financial sign-off) and G6
(production) are pending**, and nothing in this repository authorizes production or real money. Everything built so far is
development level, synthetic funds only. Decisions of the owner are in the ADRs named in each row. Last updated 2026-12-30.

## Release blockers (each must be closed, with evidence, before any real funds)

| Id | Blocker | Source | State |
|---|---|---|---|
| RB-1 | **Carry-forward of quarantines and lifts across a later restore.** A quarantine or a lift that a later restore of Transactions does not bring back is lost with it, and nothing re-applies it. It must be re-established without replaying a stale authorization: an authorization is judged again against its incident, epoch, evidence and trust version | ADR-021, owner decision 2026-12-10 | Open, mandatory before production |
| RB-2 | **Production key custody and signing.** The authority keys, the state key and the anchor key are file keys of a sandbox bootstrap; no signing tool, no custody, no rotation drill | ADR-020, ADR-021 | Open |
| RB-3 | **Production anchor.** Only a sandbox file adapter exists: not an independent failure domain, not write-once. Without an independent anchor a restore of the control plane and a rollback of the whole stack are not detected. No vendor is selected | ADR-023 | Open |
| RB-4 | **Signed anchor sequence in the lease**, and services that refuse a lower value | ADR-023 | Open (designed, not built) |
| RB-5 | **Governed re-anchor** after a legitimate restore of the control plane (two of two, then a new epoch above the anchor's) | ADR-023 | Open (designed, not built) |
| RB-6 | **Authoritative scope coverage (N3).** The operator or a manifest states the scopes; nothing authoritative lists every scope that exists. A scope that is not listed is not examined, by recovery or by the schedule | ADR-022, ADR-025 | Open |
| RB-7 | **Outbox before the first real publisher or consumer:** deterministic event identity, uniqueness on `(aggregate_id, event_type, aggregate_version)`, and an inbox that deduplicates in every consumer. Events of operations finished in recovery follow D3 | ADR-024 D3 | **Met at development level for the producer side and the generic inbox (Spec 011 D011-15, 2026-12-24); every new consumer still has to prove its own inbox.** Limits and evidence: [Spec 011 c1-rb7](../../specs/011-odds-pricing-realtime/evidence/c1-rb7.md#closure-under-d011-15) |
| RB-8 | **Capacity testing** of the provisional limits: evidence caps and ceilings, the 100,000-operation bound, run tickets, the schedule's timeouts, attempts and lease | ADR-020, ADR-024, ADR-025 | Open |
| RB-9 | Off-site backup, a backup scheduler, point-in-time recovery, high availability of the control plane and the databases | runbook | Open |
| RB-10 | A drill with real people, real approvals and real keys; measured RPO and RTO; load and soak tests | runbook, G6 | Open |
| RB-11 | A revocation made after the authorization of a lift or a reopening is not seen by Transactions or the services; raising the minimum trust version is the only fence | ADR-021 | Open |
| RB-12 | Metrics and an alert on a lift (only control log entries and the table exist) | ADR-021 | Open |
| RB-13 | A scope inventory for scheduled reconciliation, a check with several instances in several processes, and behaviour under load. A routine run does not detect an undeclared restore | ADR-025 | Open |
| RB-14 | The database role separation stops mistakes and injection, not a process that holds several credentials, and not a superuser | runbook | Open (accepted limit, to be revisited at G6) |
| RB-15 | No service limits the size of a request body or of an owner response: one authenticated caller can exhaust the memory of a service. Predates Spec 010 | Spec 010 security review | Open, mandatory before any deployment outside the sandbox |
| RB-16 | **Money of a suspended book.** Financial services do not know book states: a suspension stops no money movement and no rule says which it should stop. What is owed (settlement, refunds, withdrawals already requested) must be kept apart from new outflows, by reason of suspension | Spec 012 D012-13 | Open, mandatory before real funds |
| RB-17 | **Production identity recovery.** Place of the epoch floor, custody of the authority keys, verified images, separated host access, tested times, and a witness or journal outside the database cluster. An undeclared restore of the whole cluster is not detected | ADR-032 | Open, mandatory before production |
| RB-18 | **Protections can be passed or lost:** one person with two identities, a restore of S03, other accounts after a self-protection. All closed before any eligibility answer can be `PERMITTED` | Spec 012 | Open, mandatory before real players |

## Decided by the owner (development), recorded so they are not reopened by accident

ADR-024 D1 to D5 (conservative escalation; narrow definitive refusal; terminal outbox event with the guard of RB-7; recovery never
unblocks; an unresolved escalation prevents reopening). Evidence defaults, hard ceilings and the 100,000-operation bound as provisional
development limits. `REVERSED` reservations stay refused by the lift. The original-intent guard stays after a lift. The sandbox anchor
is accepted for development only.

## Known limits that are not blockers on their own

- The status read of a quarantine answers an unknown finding and one of another scope with the same 404, but not in the same time.

- The lift is written under `admittedWith(LIFT)`: since `4172b91` the gate row is read first, by the admission, and the admitted
  incident and epoch are compared with the signed request inside the transaction before the operation and reservation are read; the
  database trigger proves the same again (ADR-021, `c10-lift-admission.md`).
- The schedule's permission check is built from its own configuration and cannot fail today; a run that started while the fence was open
  keeps writing and freezing until it ends (ADR-025).
- A retry of a scope can briefly overlap the attempt that was cancelled in the same instance (ADR-025).

## Recovery items found by the independent reviews of the modular migration

Recorded so that they are not lost after the merge of the migration. None is a regression of the migration; the first is of the same
class as the lift defect that `4172b91` closed. The owner acknowledged them on 2026-12-15 but did not accept them as permanent
limitations: a separate scope, Recovery Admission Hardening, is prepared in
[specs/009-recovery-admission-hardening/scope.md](../../specs/009-recovery-admission-hardening/scope.md) for after PR #9 is merged,
and **the epoch-binding items must be addressed before new functional service development begins**. No database migration is
authorized.

- **Epoch binding in the quarantine, reassertion and unfinished-operation resolution.** Corrective code in the owner-directed
  spec 009 slice compares the original incident and epoch with the admitted context before these writes, prevents the reassertion
  sender adopting a later lease, and binds the owner HTTP sender epoch to its admission. A shared boundary and targeted
  architecture rule guard the quarantine and restore record writers. The owner reported the first two patches' tests passing;
  the slice was merged in PR #10 with both gates recorded as passing on the same tree, and Spec 010 checkpoint C0 recorded
  independent reviews and failing-without-the-guard evidence
  ([c0-baseline](../../specs/010-sports-events-markets/evidence/c0-baseline.md)).
- **Epoch binding in Reconciliation recovery runs (found at Spec 010 C0, corrected under owner authorization).** Run
  creation, findings, the freeze flag, a freeze baseline and completion are now written only while the writing transaction
  is admitted in the run's incident and epoch; an obsolete run ends FAILED without a digest and states no evidence
  ([authorization](../../specs/009-recovery-admission-hardening/scope.md)). Accepted limits: the wallet is still frozen and
  the confirmed freeze sequence is still remembered (never as a baseline) by an obsolete run, because both only make later
  detection stricter. As a result a later run does not restate `FREEZE_REGRESSION` for a wallet that is still frozen, and
  after its release one further refreeze can follow from the higher sequence recorded earlier. A run whose finish is
  refused stays RUNNING: after an incident change it blocks only the passed incident; with no valid lease it blocks the
  next run of the current incident, as before (V10). A lease that lapses after a run ended and before it is stated also
  answers `EPOCH_CHANGED`; that run keeps its status and digest, states nothing and must be run again. The architecture
  rule for bound recovery writes still covers Transactions only.
- **`LIFT_NOT_STATED` is retryable although the control plane may refuse with a 4xx.** A refusal that cannot succeed on repetition is
  reported as retryable. The retry is harmless (it records nothing and states again) but a caller may loop. Distinguishing the two
  changes a contract and needs approval.
- **No database check of `lift_epoch`.** An optional database-level check that the stored `lift_epoch` is the epoch of the gate in
  force at the write needs a forward migration, which needs owner approval (the migrations and the schema are unchanged).
- **The module graph does not restrict the external dependencies of the `dataaccess`, `messaging` and `integration` modules**, apart
  from the ORM policy (`docs/engineering/architecture-testing.md`, Limits).

## Dependency security remediation (owner-authorized exception, 2026-12-22)

CVE-2026-118028 (Apache Tomcat, RewriteValve `[F]`/`[G]`/`[R]` rules do not stop processing; critical) was published after the
Image Gate had passed on `af7faf9`. The scan of the images at `41a9c02` found `tomcat-embed-core` 11.0.27, which Spring Boot 4.1.3
manages, in every service image, and the gate refused it. The owner authorized one strictly scoped remediation: the root POM sets
`tomcat.version` to 11.0.29, the release the advisory names as fixed, through the Spring Boot dependency management. No other
dependency changed, no suppression or exclusion was added and no gate was relaxed. The resolved `tomcat-embed-core`,
`tomcat-embed-el` and `tomcat-embed-websocket` are all 11.0.29 in every module of the reactor (`mvn dependency:tree`). Outcome of
the gates on the remediation commit: see the pull request description.

## Evidence that is incomplete, and is not to be read as more than it is

- **Mutation testing of the lift.** An earlier session mutated eight guard sites in seven files. Its record is partial: the two
  database and integration mutants and the admission mutant were seen caught; the per-mutant record of the others was lost with that
  session and is **not claimed**. The restoration of every site was verified independently (byte-identical to the saved copies).
- **Timing tests.** `FenceRaceIT` and `RecoveryFenceIT` passed three isolated runs and the gates after their fix. That is the absence of
  an observed failure, not proof that the race cannot occur.
- All reviews of this repository, including those by a separate model session, are static reading and are not a financial approval.
