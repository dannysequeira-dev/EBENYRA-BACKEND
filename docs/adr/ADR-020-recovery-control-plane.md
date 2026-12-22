# ADR-020 — External recovery control plane

- Status: accepted for implementation (owner approval of the external recovery control plane and
  two-of-two signing). **The control plane has its trust registry, checkpoint
  registration, incidents, signed lease, approvals, revocation and reopening, and the four financial
  services are fenced by it**: [Implementation status](#implementation-status) governs what exists.
- Date: 2026-12-01
- Owner: Danny Sequeira
- Affects: new deployable `recovery-control`; later S24, S25, S28, S29, deployment configuration and
  the backup and restore procedure

## Context

[ADR-019](ADR-019-recovery-architecture.md) mechanism M5 needs a recovery fence that a restored
database cannot forget. It placed an epoch floor and verification keys in deployment configuration.
The owner then required checkpoint state and incident state to be authoritative and outside the
financial databases. Configuration cannot hold changing state.

## Options

1. A signed append-only file and a command line tool: rejected. A file has no atomic counter,
   idempotent registration or concurrency control, and a rolled-back file is still validly signed.
2. Embed it in S32 operations: rejected. S32 is a business capability that is design only.
3. Keep the epoch floor in deployment configuration only: rejected by the owner's requirement above.
4. A new deployable with a private database in a separate PostgreSQL cluster: **chosen**.

## Decision

- `services/recovery-control`, package `com.ebenyra.recoverycontrol`, profile Moderate DDD +
  Hexagonal ([ADR-018](ADR-018-architecture-patterns.md)). It is outside the service catalog and has
  no S number, because it is not a business capability. It owns recovery epochs, checkpoint
  registration, the authority trust registry, approvals and an audit log, and no financial data.
- Database `db_recovery_control` in its own cluster, with its own credentials, volume and network.
  No role of a financial service exists there. It is never restored together with a financial
  database.
- **Two of two.** Reopening needs the approval of a technical and of a financial authority. A trust
  document that names the authority keys is valid only with the signatures of both a technical and a
  financial root. Configuration holds the accepted root fingerprints, and no root may be accepted for
  both authorities.
- No private key enters the system or the repository. The services verify Ed25519 with the JDK
  (`platform.core.SignedStatements`) over canonical bytes (`platform.core.CanonicalStatement`).
- Where this changes ADR-019 M5: the authoritative epoch, checkpoint and incident state is in the
  control plane. The configured epoch floor and verification of both approvals by every service stay.
  The control plane alone cannot make a service accept an opening: it can keep services fenced, and
  it can present an opening only with two approvals that verify against roots in the configuration of
  the service. What a service cannot check is stated under
  [What a service verifies](#what-a-service-verifies).

### Trust registry

`POST /v1/recovery-control/trust-documents` accepts an `ebenyra-recovery-trust/1` statement with the
two root public keys and signatures. The permission only allows submission.

- Both signatures are verified over the exact bytes before the content is read.
- A principal has one role and one subject; a subject is one principal; a key identifier stays with
  one principal; a public key is registered once, ever.
- Versions advance by one and name the digest of their predecessor; the first is version 1 after 64
  zeros. Repeating the current document changes nothing.
- A registered key version never changes. A later document may omit it.
- The root pair stays the same unless the current document announced the new pair.
- A key is accepted only as an exact Ed25519 SubjectPublicKeyInfo that is not of small order.
- The log entry, document, keys and control head commit in one local transaction. One advisory lock
  serializes registrations.

### Checkpoint registration

`BackupCheckpointSequence` and `RecoveryEpoch` are two counters. A backup set is registered by one
credential (`recovery-control:backup-register`) and verified by another
(`recovery-control:backup-verify`); one credential cannot hold both. Registration is idempotent by
the digest of the canonical `ebenyra-backup/2` or `ebenyra-backup/3` manifest and consumes no number. Verification takes
the next number in the same transaction as the log entry, the registration and the head, and never
changes the epoch. The database refuses a head that advances without a registered set, and a
registered set that the head does not reach.

A set is accepted only if its recorded evidence agrees with the head and itself: environment and
deployment; each of the four databases once, dumped Ledger, Wallet, Transactions, Reconciliation; the
head epoch and an open gate in every database; the criterion `owners-before-transactions` met; and no
database counter or schema version behind the newest registered set of the same epoch. Only while the
head is `OPEN`. The same checks run again at verification. The manifest holds no time.

The control plane compares what the manifest states. It reads no dump: that the files exist, match
their digests and are consistent is the attestation of the verifier. The sandbox scripts of `scripts/dr/`
produce a set, and a separate script with the verifier credential restores it and attests the digest of the report
it recomputes; a restore script compares the manifest with the registered checkpoint
(`GET .../checkpoints/registrations/by-sequence/{sequence}`) and with the declaration of the incident
(`GET .../incidents/{id}`, which shows the declared checkpoint digest). No production tool and no custody exist.

### Incidents, evidence and the signed lease

- **Only a formal initiation advances the epoch**, by one, from any phase. The caller names the
  incident, so that a retry advances nothing. A new incident replaces an unfinished one.
- The phases run `FENCING`, `FENCED`, `RESTORING`, `REASSERTING`, `RECONCILING`,
  `AWAITING_AUTHORIZATION`, and back to `RECONCILING` when evidence changes. No operator step leads to
  `OPEN`. Phases persist, so an interrupted recovery resumes.
- `FENCED` needs the lease TTL plus the transaction timeout plus two seconds on the control clock, and
  a fenced gate report from every service that asked for a lease since the start. A worker takes that
  one step and no other.
- A restore is declared once, while fenced: a registered checkpoint of this environment with the
  restored services, or nothing (sequence 0). The first epoch restores nothing. The newest sequence is
  never lowered.
- `REASSERTING` needs all four services to report a gate ready for it.
- Evidence is canonical statements bound to the incident and epoch, kept once. Reconciliation states
  runs; Transactions states quarantine, reassertion and escalations; only an operator reviews an
  escalation. `RECONCILING` needs a last pass without progress and without steps to retry, over `ALL` scopes (a pass over one scope is no
  evidence for the others), that lists the escalations that stand: those raised and not superseded by an appended
  resolution.
- The freeze needs: such a last pass, every refused step escalated or later applied, every
  escalation reviewed, at least one run, and for every scope a newest run that passed or has every
  finding quarantined by a quarantine that equals the proposal of the run for that finding (a lost effect of a
  succeeded operation has none and is never resolved this way). A quarantine is kept only if a kept run names its
  finding and its digest equals that proposal. A governed lift of a quarantine is built separately (ADR-021: its own tables, approvals and authorization, and `LIFT_NOT_APPLIED` keeps an incident from being frozen while an authorized lift is not stated as applied); it does not change what makes an incident eligible. A newest `INCONCLUSIVE` or `FAILED` run blocks. New evidence clears the frozen
  digest.
- The frozen digest is the SHA-256 of an `ebenyra-recovery-evidence/1` document. The binding endpoint
  returns the document and every item, so that an authority can compute it again.
- **Lease.** `ebenyra-recovery-state/1`, defined once in `platform.core.LeaseStatement` with its
  verification: state key signature, echoed challenge, environment, deployment and service, and an
  epoch at or above both the configured floor and the gate of the service. One credential per service,
  named like it. Intake opens when Ledger, Wallet and Reconciliation report an open gate.
- **State key.** Behind the `StateSigner` port. The only adapter reads a PKCS#8 Ed25519 file that the
  environment supplies at start; it refuses to be built outside the sandbox. With no file, no lease is
  given and no phase changes. No key is committed, and no KMS or HSM adapter exists.
- The configured epoch floor is checked by that verification. No service calls it yet.

### Approvals, revocation and reopening

- An `ebenyra-recovery-approval/1` statement binds environment, deployment, action, incident, epoch,
  checkpoint sequence and digest, evidence digest, the control head at the freeze, role, principal,
  subject, key identifier and version, trust version, nonce, issue and expiry. Only `REOPEN` is
  accepted; `REANCHOR` and `ADMIT_LEGACY_CHECKPOINT` are refused as not built.
- An approval counts only while: it is bound to the current frozen incident; the current trust
  document, verified again against the configured roots at each use, gives that key to that
  principal, subject and role; the signature verifies; the key is not revoked and is inside its
  validity; and the approval is at most 24 hours long, issued at most 120 seconds ahead and not more
  than 120 seconds past its expiry. A nonce is accepted once, ever, also for identical bytes.
- One pending approval per role. A valid one is never displaced; one that no longer counts is voided
  when its role submits again.
- Pending approvals are voided by a new incident, by changed evidence, by a new trust document and
  by revocation.
- **Reopening is an explicit operator request** and the only way to `OPEN`. Under the head lock it
  first checks that the frozen evidence is still complete and unchanged, then judges both approvals
  again, and requires one technical and one financial approval from two principals, two subjects and
  two keys. It consumes both and opens with intake closed. Nothing reopens by itself.
- The lease of an open epoch carries the two approvals, their trust document and, in the signed
  statement, the digest of the pair, so that a service can verify the opening against its own roots.
- **Revocation** (`ebenyra-recovery-revocation/1`) is signed by the key itself or by a root of the
  current document that configuration accepts, and takes effect when recorded. `COMPROMISED` also
  voids the other pending approval of the same incident, and starts a new incident if the key took
  part in the reopening of the open epoch. Consumed approvals are never rewritten.
- Every refused or unexpectedly failed approval, reopening and revocation that reaches a use case is entered in the control
  log, in a transaction of its own, with the refusal code and a digest of the submission. A request
  refused for authentication, permission or shape before that is not entered. Refused trust
  documents are still not entered.

### What a service verifies

`platform.core.ReopeningVerifier` is the one verification, shared by every service (it is built and
tested in `libs/platform`; no service calls it yet). `FenceMonitor` holds the result.

- **The state.** The state key signature, the echoed challenge, environment, deployment and service,
  and an epoch at or above both the configured floor and the gate of the service
  (`LeaseStatement.verified`). The floor of the watermark must belong to the signed epoch.
- **An open epoch from 1 needs its opening.** It is refused without a proof. The verifier checks both
  root signatures over the trust document against fingerprints in the configuration of the service;
  that the document is for this environment and deployment and not older than a configured minimum
  trust version; that no authority key is a root key; that exactly two approvals, one technical and
  one financial, name this environment, deployment, incident, epoch, checkpoint, evidence and trust
  document; that their keys belong to the principal, subject and role that the document names and
  verify the signatures; that the two are different principals, subjects (after NFC and lower
  casing) and keys; and that the digest of the pair equals the signed `authorization`. The proof is
  never trusted for its own sake: it travels beside the signed state and is verified in full.
- **Expiry means expiry at the reopening.** The state signs `reopened-at` and `reopened-log-seq`.
  Approvals and keys are judged at that time, with the 120 second skew and the 24 hour limit.
  Judging them at the time of the lease would make every service fence itself about a day after each
  reopening. No clock of the service takes part.
- **Legacy.** The state before the first recovery epoch is refused unless the service is configured
  for it, and then only while its gate, the event table of its gate, the configured floor and every lease
  it has held show epoch 0.
  Once any of them shows epoch 1 or more it is never accepted. A restart forgets the leases it held, so a
  database restored to before epoch 1 under a control plane at epoch 0 is stopped only by the configured
  floor: an operator raises `EBENYRA_RECOVERY_EPOCH_FLOOR` to the opened epoch after the first reopening
  ([runbook](../operations/disaster-recovery.md#after-the-first-reopening)). Without the configuration the service
  admits nothing before the first reopening, which is the fail-closed choice.
- **Lease time.** A lease counts from the moment the request was sent, on a monotonic clock, and for
  the shorter of the stated time and a configured maximum. A state that fails verification removes
  the lease at once. An answer that does not come lets it run out.
- **What a service cannot check.** Revocation: revocations exist only in the control plane. A
  compromised key that took part in an opening makes the control plane start a new incident, which
  fences every service; a service never sees the revocation itself. A compromised control plane that
  holds the state key and presents revoked but unexpired keys is not detected by services until the
  configured minimum trust version is raised past the document that lists those keys. Services also
  cannot check that the approvals were consumed, that the evidence was complete, or that two keys
  belong to two people.

### The fence in the four services

Wallet, Ledger, Transactions and Reconciliation each hold a **gate** in their own database
(`recovery_gate`, one row, with an append-only `recovery_gate_event`), and every change of a financial
table is admitted under it. The configuration of a service names the control plane, its public state
key, the fingerprints of the two roots, the epoch floor and a minimum trust version. There is no
setting that disables the fence: a service without that configuration does not start.

- **Admission (spec 8).** Every mutating path of a use case runs in `UnitOfWork.admitted(mode, ...)`,
  whose first action is `JdbcAdmissionGate.admit`: the verified lease must allow the mode, then the gate
  row is read `FOR SHARE`, its epoch must equal that of the lease, an opening mode needs an open gate
  that carries the very authorization the lease names, and the transaction states
  `<epoch>:<mode>:<lease phase>`. The gate read is the first statement of the transaction, before the lease
  is consulted: the server transaction and its `transaction_timeout` start there, and a lease that ran out
  while the read waited is refused (`JdbcAdmissionGateTest`). A rule that also refused a lease with less time
  left than the transaction timeout was not added: the control plane already waits for the lease time plus the
  transaction timeout, counted from the lease that was valid when the transaction began, and with the default
  10 second lease and 5 second interval such a rule would refuse admissible work.
  Modes: `REGULAR` (new work of the service itself), `INTAKE` (client intents and decisions; it needs
  the signed intake flag, which opens last), `RECORD` (recording the outcome of a step that was
  already sent, in every phase), `FREEZE` and `RECONCILE` (every phase), `REASSERT` and `QUARANTINE`
  (their phases). Reassertion, escalation and quarantine use them; see [ADR-019](ADR-019-recovery-architecture.md).
- **The database checks it again.** An `AFTER INSERT OR UPDATE ... FOR EACH STATEMENT` trigger on every
  financial table and outbox reads the gate `FOR SHARE`, requires the stated epoch to equal the gate's
  and the mode to be one that the table allows, and refuses a regular or intake write unless the gate is
  open. A path that skipped admission, and the owner role too, fails there with `RECOVERY_NOT_ADMITTED`. The
  functions of the gate resolve names in their own schema before any temporary one (`SET search_path`), and
  neither `PUBLIC` nor the runtime roles may create temporary tables. Every table of the four services has a
  `BEFORE TRUNCATE` refusal. The owner role runs migrations: it can still drop a trigger, disable it or replace
  a function, so these guards stop a mistake and a statement that should not have been written, not a
  malicious or compromised owner. Statement logging and separate custody of the owner credential are the
  controls that remain, and neither is built.
  The statement trigger cannot tell a freeze from a balance change, so a row trigger of the Wallet (it runs
  before the others) lets a `FREEZE` change only the status, its reason, its sequence and the version
  (`RECOVERY_NOT_ADMITTED`). The database is no wider than the application: `REASSERT` cannot insert an operation,
  a reservation, a wallet or a release request, and `QUARANTINE` is admitted only while the lease phase is
  `RECONCILING` (third review, M4; `RecoveryFenceIT`).
- **Transitions.** `FenceCoordinator` asks for a lease every few seconds and once before the service is
  ready. When the lease wants another gate it removes the lease first, changes the gate row and writes
  its event in one transaction (which waits for every transaction admitted before), and asks again so
  that the control plane sees the committed gate. The gate never goes to an earlier epoch, and within an
  epoch never to an earlier control head: the trigger of the gate refuses it, and a lease that states a head
  behind the gate is not followed and leaves the service fenced (`FenceCoordinatorTest`, `RecoveryFenceIT`).
  A restart
  clears nothing: the row is read, and nothing is admitted without a verified lease of the same epoch.
  While the control plane restores, the gate is `REASSERTING` so that the services can acknowledge it;
  the lease itself still allows reasserting only in its own phase.
- **Epoch header.** An owner effect command (Wallet hold, capture, release, binding and credit; Ledger
  post and reversal) carries `Ebenyra-Recovery-Epoch`. Without it the answer is 400
  `RECOVERY_EPOCH_REQUIRED`, with another epoch than the lease 503 `RECOVERY_EPOCH_MISMATCH`, and
  without a lease 503 `RECOVERY_FENCE_UNAVAILABLE`, before any use case runs. The validated sender epoch is
  scoped to the synchronous owner handler and compared again in admission, after the gate row is locked and
  before the admission setting or any effect is written. A mismatch at admission also answers 503
  `RECOVERY_EPOCH_MISMATCH`. Transactions sends the epoch of its lease at the moment it sends regular work;
  a reassertion sends only if that lease matches the original run's incident and epoch and permits REASSERT.
  Without the required lease no effect is sent.
- **Workers.** The recovery worker claims only as `REGULAR` work and waits while fenced; the expiry
  worker first asks to be admitted as `REGULAR` work and, if it is refused, does nothing and waits for
  the next cycle; the cancellation it creates is `REGULAR` work too. Recording a step, a deferral or a
  blockage is `RECORD`, admitted in every phase because it states a fact and not a new effect.
- **Intake opens last.** Client intents and decisions are `INTAKE`: they need the intake flag that the
  control plane signs only after Ledger, Wallet and Reconciliation report an open gate. While it is
  closed the owners already take the effects that Transactions sends and the workers finish what was
  accepted. The ordering by the control plane is tested there (`LeaseIT`); here only the reaction of
  the services is (`FenceRaceIT.intakeOpensAfterOwners`).
- **In-flight work.** An operation accepted before the fence either completes or stays pending,
  whatever step it stood at; nothing new is admitted once all gates are fenced, although clients go
  on asking, and after the reopening each accepted operation is finished by the same idempotent commands,
  which the owners deduplicate by derived identity. In one run with 30 concurrent clients every accepted
  operation ended with one journal and one movement
  (`FenceRaceIT.incidentWithInFlightOperationsAdmitsNothingNewAfterAcknowledgement`); that is what was
  observed, not a proof of exactly-once effects (see the race analysis below). A journal
  that was written before the fence and a credit that was refused after it are completed later by the
  same idempotent commands: the owners hold a half effect for the length of the incident, which
  reconciliation reads as in flight, not as drift.
- **No distributed transaction.** Nothing here spans databases. A remote call is never made inside a
  transaction.

**Race analysis and limits.** The guarantee is that, once the gate of a service has changed, no
transaction admitted under the old state commits after the change, and that no new one is admitted.

| Race | How it is closed, and what stays |
|---|---|
| Admitted, then an incident starts, then the write runs | The write holds the gate `FOR SHARE`; the change of the gate waits for it. The write either commits first, a real effect that the owner records and reassertion rolls forward, or sees the new gate and rolls back with a retryable 503 |
| A service that never learns of the incident (crashed, partitioned) | Its lease runs out the stated time after it sent its request, and the control plane declares `FENCED` only after that time plus the transaction timeout plus two seconds. The runtime role of each service carries `transaction_timeout` (5 seconds, set at provisioning in `deploy/postgres/init-service-dbs.sh`) and each service states it on its connections too. The control plane refuses a configured transaction timeout below that value. A compromised role can still reset it |
| A remote call in flight when the fence lands | No remote call runs inside a transaction. The owner commits or refuses atomically against its own gate; Transactions treats a 503 as unknown and sends the step again later in the new epoch |
| A restored older gate row | The row's epoch is below the lease's: admission and the trigger refuse it, and the coordinator raises it from the lease. A row restored within the current epoch is not detected by the gate. It is detected only through the watermark: when the service reports a value below the floor of that epoch, the control plane refuses its lease and the service stays fenced (see the watermark rows below). A restore within the last lease interval before the dump is not detected |
| A forged open gate row | Admission also needs the lease to agree and the row to carry its authorization digest. The runtime role can write the row and the admission setting itself: that stops a mistake, not a compromised runtime role |
| An effect that was admitted and committed before the fence | It is real. Nothing here claims exactly-once: the owners deduplicate by derived identity, and a lost effect is found by reconciliation, not prevented |
| A freeze while a database is being restored | `FREEZE` is admitted in every phase, `RESTORING` included, because a freeze only protects and must never wait for a recovery. A freeze that lands in a database just before the restore replaces it is lost with the replaced data. The recovery run of Reconciliation reads the freeze evidence (`FREEZE_REGRESSION`) and applies a lost freeze again. Refusing freezes during `RESTORING` was not chosen: it would also block the governed path of a person who must freeze a wallet during a recovery. This is a known limit, not a closed one |

Not claimed: detection of an arbitrary restore, zero data loss, exactly-once effects, or any
production readiness. An outage of the control plane fences all money movement after the lease time,
which is the chosen fail-closed cost.

### Choices made while building it

The approved design left these open or could not be built as written.

| Subject | Choice and reason |
|---|---|
| Key text in a trust document | Unpadded base64url. A canonical value cannot hold `/` or `=` |
| Key digest | SHA-256 of the 32 key bytes. `SignedStatements.keyDigest` hashed the whole SubjectPublicKeyInfo before; nothing had stored a digest |
| Key identifier ownership | A trigger. The designed unique index on identifier and principal would refuse a second version of a key and allow an identifier to move |
| `trust_document` | Also stores both root public keys, because configuration holds fingerprints and the signatures must remain verifiable |
| `control_log` | Also stores the writing transaction, which the head trigger compares |
| Control head creation | By the first trust document, at epoch 0 in phase `LEGACY`; a migration does not know the deployment |
| Privileges | Named tables, so nothing on the migration history; `UPDATE` limited to the columns that change. `TRUNCATE` is refused for every table |
| Signature verification | The domain calls `SignedStatements`, which is a pure shared function. A port around it would add no boundary |
| When a set is registered | Only while the head is `OPEN`. A set taken during a recovery or before the first epoch is refused; admitting a pre-cutover set (`ADMIT_LEGACY_CHECKPOINT`) is not built |
| Staleness | Judged by the database counters and schema versions of the newest registered set of the same epoch. The design did not say how an old set is recognised without a time |
| "Schema versions match across the set" | The four databases have independent version numbers, so equality between them means nothing. They are compared per database with the newest registered set |
| A failed verification | The verifier may attest `FAILED`, which rejects the set for good |
| Manifest reading | The adapter picks the fields; the domain renders them again and requires the same bytes |
| Incident row | A forward migration lets the runtime role update only the declaration, freeze and reopening columns. A trigger allows each only in its phase, for the incident that the head names |
| Evidence document | Plain canonical lines, not a signed statement, because a run line is longer than a statement value. It adds an `items` line over every kept item, so that nothing changes without changing the digest |
| Runs of one scope | The newest run of each scope decides, and "newest" is the highest run sequence, never the order of arrival. Before a run reads anything, Reconciliation asks `POST /v1/recovery-control/incidents/{id}/runs` for a ticket of its scope (`tenant.book`); the control plane numbers the tickets of an incident and scope 1, 2, 3 under the head lock, writes each to `run_ticket` and to the control log (`RUN_TICKET`), and keeps a run statement only if its `run-sequence` equals the highest ticket of its scope (`RUN_SUPERSEDED`, 409, otherwise). The same rule is a database trigger. Earlier kept runs stay in the digest. A finding identifier names one finding of one scope in the whole incident: `incident_finding` is filled when a run is kept and another scope that states the identifier is refused (`FINDING_ID_REUSED`, 409; also a database trigger). Reconciliation allows one `RUNNING` recovery run per incident, tenant and book (a partial unique index), and a run that gets no ticket is `FAILED`, states nothing and never passes |
| Run statement version | `ebenyra-recovery-run/2` adds `run-sequence`, the counters `consistent`, `in-flight`, `uncertain`, `inconclusive`, `discrepant`, `orphans` and `finding-count`. The parser refuses a `PASSED` run with any counter but `consistent`, a `DISCREPANCIES` run with an unexamined wallet (in-flight, uncertain or inconclusive) or with no discrepant wallet and no orphan, and a finding count that is not the number of findings. A submitted `run/1` is refused (`INVALID_EVIDENCE`). A `run/1` that an earlier version kept is read as a legacy run: it never counts, so an incident whose only run of a scope is legacy is `EVIDENCE_INCOMPLETE`, and a finding that only a legacy run names cannot be quarantined (`QUARANTINE_NOT_CURRENT`). Migration V6 adds the summary columns of the run to `incident_evidence` with CHECK constraints (`statement_version`, `run_scope`, `run_status`, `run_sequence`, `unexamined`, `discrepant`, `orphans`, `finding_count`; legacy rows keep NULL). The constraints bind the columns, not the body: the control plane writes both from one parsed statement and parses the body again on every read, but a runtime role that wrote disagreeing columns would not be detected by the database (ADR-024, slice H1-C) `ebenyra-recovery-run/3` adds `pending-operations` and `pending-operations-digest` (the pending operations that Transactions listed for the scope when the run read it). A `run/2` stays readable and is never read as a `run/3`; for an incident with a declared restore it never counts at the freeze (`EVIDENCE_INCOMPLETE`). Migration V10 adds the summary columns `run_pending_count` and `run_pending_digest`, NULL for a `run/2` |
| Required scopes | The control plane cannot know which scopes exist. It requires at least one run; the authorities must judge whether the bundle covers what it should |
| Escalation review | The design required reviewed escalations and named no way to review one. It is an evidence statement that needs `recovery-control:operate` |
| A restore of nothing | Allowed after the first epoch too, for an incident without a restore. The authorities sign sequence 0 |
| Gate reports | Kept only for the current epoch and only while that phase is awaited |
| Control clock | `ControlClock` is a port, so that deadlines and expiry are tested without waiting. One test uses the real clock and worker |
| Revocations per key | One per key version and reason, by a forward migration, so that a rotated key can later be reported compromised |
| Trust change | Voids pending approvals, because each names the trust version under which it was made |
| Proposed values | The design proposed the lease times, the 24 hour validity, the 120 second skew and the new incident after a compromise. They are built as proposed; no separate owner decision on them is recorded |
| Reopening guard | The database allows `OPEN` only along the phase graph and, from `V5`, only in the transaction that consumes one approval of each role for the incident of the head. It checks no signature, so it stops a mistake, not a runtime role that writes consistent rows |
| Epoch guard | From `V5` a new epoch needs the incident row of that epoch, named by the head |
| Subject separation | Subjects are compared after NFC and lower casing, in the domain and in a unique index. The system enforces distinct principal strings, subject strings and key material. It cannot prove that two people hold the two keys; that rests on the two root holders |
| Roots and authority keys | No authority key may be a configured root, a signing root or an announced next root, at registration and at every use |
| Approvals after reopening | Accepted only while the incident awaits authorization; others are refused and audited |
| Watermark floor | Kept per service and epoch, and signed with the epoch it belongs to (`watermark-epoch`). Only an open gate of the open epoch raises it, so a declared restore starts a floor of its own and a report of an earlier epoch raises nothing in the new one. A report below the floor of the same epoch is a regression: the lease is refused with `RECOVERY_WATERMARK_REGRESSION`, the regression is kept on the row of that service and epoch and never cleared within the epoch (a counter that catches up does not lift it), and the new epoch's own floor starts clean. The floor itself is never lowered |
| Unexpected failures | A use case that audits refusals also records an unexpected runtime failure with the code `UNEXPECTED_FAILURE`. It does not say whether the work committed |
| Revocation scope | One key version. Revoking a person for `PERSONNEL` also needs a trust document that drops the other keys of that principal |

### Database roles and the gate pool

Owner decision (2026-12-09): review the role boundaries of the four financial databases and of the control database,
separate what can be separated, test the real privileges, and do not claim protection against a compromised database
administrator. Details, the full role table and the threat model are in the
[runbook](../operations/disaster-recovery.md#database-roles-and-threat-model); the decision is this:

- **Roles per database**: `<svc>_owner` (migrations), `<svc>_app` (runtime), `<svc>_gate` (the only runtime role that updates
  the gate row and inserts gate events), `<svc>_backup` (`CONNECT` and `SELECT` on tables and sequences, for `pg_dump`) and
  `<svc>_ro` (read-only operations). One role of the financial cluster, `dr_restore`, has `CREATEDB` and may `SET ROLE` to the
  owner roles without inheriting them. The control database has an owner, an app, a backup and a read-only role and no gate
  role: its state moves in the same transaction as its log entry and evidence, so a second pool cannot hold that right.
- **Grants**: in one forward migration per service, run by the owner (`wallet` V10, `ledger` V6, `transactions` V12,
  `reconciliation` V11, `recovery-control` V13). The revocations from the runtime role always run. A grant to a role that
  does not exist in a cluster is skipped with a notice, because the roles belong to the cluster and are provisioned by
  `deploy/postgres/init-service-dbs.sh`, as `<svc>_app` is. A missing gate role fails closed: nothing then moves the gate,
  and the service refuses to start without a gate credential.
- **The gate pool**: `FenceCoordinator` changes the gate through its own pool (`GateDatabase`, `ebenyra.gate-db.url`,
  `.username`, `.password`; two connections by default). It is not a `DataSource` bean, so it cannot replace the runtime data
  source. There is no default and no fallback to the runtime role or the owner, in tests or elsewhere: the tests provide the
  gate credential. A service without it does not start, and neither does one whose gate role is the runtime role (checked with
  `current_user` before the first gate change, and the gate is not moved until the check has passed).
- **A lock needs a write right**: `SELECT ... FOR SHARE` of the gate row, which admission takes, needs `UPDATE` on one column
  of the table in PostgreSQL (verified on the sandbox image: denied without it, allowed with `UPDATE (singleton)`). The runtime
  role keeps that one column grant, and a trigger refuses any update of the gate row by a role without `UPDATE` on `epoch`.
  The alternatives were to change the fence to another lock or to move the lock to another table, which would change what the
  fence guarantees and was not done.
- **`SECURITY DEFINER` is not a general pattern.** Audit of every migration, test and script: one function with it ever
  existed (recovery-control V9), replaced in V11; no other. A catalog test per database fails if a function with it appears
  unless it is on a list of justified exceptions in the test, which is empty; an entry needs a pinned `search_path` and no
  `EXECUTE` for `PUBLIC`, and the test proves that its own check can tell those apart.
- **Backup and restore**: `pg_dump` runs as `<svc>_backup`; a scratch database is created and restored by `dr_restore`
  (`pg_restore --role=<svc>_owner`) and read by `<svc>_backup`; replacing a live database is the superuser break-glass step
  of the sandbox and is documented as such.

What this does not do: it does not protect against code execution in a service process (it holds the runtime, gate and, through
Flyway at start-up, owner credentials), against the owner, against a superuser, or against `dr_restore` used as an owner; the
runtime role can still state `ebenyra.admission` and reset its timeouts. It proves the separation of duties between roles in
a sandbox with synthetic credentials and trusted local authentication, not production controls.

### Fail-closed limits

- It starts only with the environment `sandbox`. No production custody of keys is selected.
- With no configured root it refuses every document. The shipped sandbox configures none.

## Implementation status

| Part | State | Evidence |
|---|---|---|
| Module, image, private cluster, ArchUnit registration | Implemented | Local gates |
| Schema with append-only and monotonic guards | Implemented, with forward migrations for the checkpoint sequence, incident progress and revocations | `ControlDatabaseIT` |
| Trust registry | Implemented | `TrustDocumentTest`, `TrustRegistryIT` |
| Checkpoint registration | Implemented in the control plane. No tool produces or verifies a backup set, and a set can be registered only after an authorized reopening, with simulated services | `CheckpointRegistrationIT`, `ReopenIT`, `ControlDatabaseIT` |
| Incidents, state machine, evidence, deadline worker | Implemented in the control plane and used by the four services (leases, gate acknowledgements, evidence). The integration tests of the services use a stand-in, the image gate the real one. A watermark regression starts no incident by itself: the control plane refuses the lease of that service, logs it and exports it, and a person opens an incident | `RecoveryIncidentTest`, `EvidenceSetTest`, `IncidentLifecycleIT`, `ControlDatabaseIT` |
| Bounded evidence (N4) | Implemented in the control plane. A submission parses only its own statement; what is kept is read from summary columns (migration V7). An incident holds at most 20 runs per scope, 64 MiB and 200,000 findings by default (the owner approved these on 2026-12-10, with the hard ceilings 100, 256 MiB and 1,000,000 and the bound of 100,000 operations, as provisional development limits; production values need capacity testing), refused as `EVIDENCE_LIMIT`, entered in the control log, and counted again by a database trigger that reads them from `recovery_limits` (migration V12): a table that only the owner role writes, at migration time, from the configuration that the control plane validated on start, and that the runtime role can only read. Configuration that is not positive or is above a ceiling stops the start. A breach makes the incident ineligible for good, and nothing deletes evidence or lifts it; a new incident is the way on. The binding that an authority is shown is bounded by the byte limit and refused as `BINDING_TOO_LARGE` when the limit was lowered below what is kept | `BoundedEvidenceIT`, `ControlDatabaseIT`, `RecoveryControlPropertiesTest`, `EvidenceSetTest`, `LegacyRunMigrationIT` |
| Findings of a committed run (L7) | Implemented. Migration V11 replaces the `SECURITY DEFINER` trigger of V9, which read `xmin`, by slots: every finding of a run takes one of the slots 1 to the number of findings that the run states, a slot is used once, and an invoker-rights trigger with a fixed search path refuses a finding for a run that its transaction cannot see, a run that holds no slots, or a slot outside the range. The owner decision was that `SECURITY DEFINER` is not a general pattern in this repository: no function in the schema has it, and a test asserts that from the catalog | `FindingSlotIT`, `BoundedEvidenceIT`, `LegacyRunMigrationIT` |
| Governed quarantine lift (ADR-021) | Implemented at development level in the control plane (migration V15: requests, approvals and authorizations, append only; a lift approval is bound to the whole request, to the roles, keys and trust version, and replays and expiries are refused as for a reopening; authorization is signed with the state key; an authorized lift that Transactions did not state as applied keeps the incident from being frozen, from summary columns; the evidence document has a `lifts` line only when lifts exist) and in Transactions (`quarantine_lift`, the mode `LIFT`, a verifier against its own roots). Not built: custody of the authority keys, a metric or alert, carry-forward of lifts across a later restore | `LiftPolicyTest`, `EvidenceSetTest`, `QuarantineLiftIT`, `LiftVerifierTest`, `QuarantineLiftServiceTest`, `QuarantineLiftDatabaseIT`, `QuarantineLiftEndToEndIT` |
| Run tickets (L9) | Implemented. Only the Reconciliation credential issues a ticket, only while the incident reconciles or awaits authorization, serialized under the lock of the head. A ticket while the authorities are asked returns the incident to reconciling and voids the pending approvals, which can never reopen it. The log entry says why it was issued and what it superseded. An outstanding ticket blocks eligibility; the tickets of a scope are bounded (5 outstanding, 100 in all by default, ceilings 20 and 500) by the application and by a trigger, refused as `RUN_TICKET_LIMIT`, and the refusals reach the control log at most once in 15 minutes for a scope | `TicketHardeningIT`, `RunOutstandingIT`, `ControlDatabaseIT` |
| Watermark regression (M3) | Sticky within its epoch until a subsequent governed recovery epoch, which has a clean row; no role and no code path lowers or clears it, and no clear endpoint exists (owner decision) | `WatermarkRegressionIT` |
| Declared scope list (N3, part 1 of [ADR-022](ADR-022-recovery-scope-coverage.md), option 1 only) | Implemented. The restore declaration may carry a scope list; eligibility needs a counting newest run for every listed scope, and a run for another scope is refused. The list is signed into the evidence document. **N3 stays open**: the operator still chooses the list, and no authoritative source of the scopes exists. ADR-022 option 2 (the expected scopes of an `ebenyra-backup/3` manifest) is approved and built at development level since 2026-12-09, with the limits in that ADR: a declaration only adds to them. The evidence document type stays `ebenyra-recovery-evidence/1` and is not versioned for this: the optional `scopes=` line is present only when a list is declared and is absent otherwise, so a document without a list is byte for byte as before; `expected-scopes=` and `coverage=` follow the same rule for a third manifest. | `ScopeCoverageIT`, `EvidenceSetTest`, `RecoveryIncidentTest`, `ControlDatabaseIT` |
| Signed lease and state key | Implemented, with the sandbox signer only. The four financial services request, verify and obey it | `LeaseIT`, `FileKeyStateSignerTest` |
| Approvals, revocation, reopening | Implemented in the control plane. Authority and root keys exist only as keys that tests generate. No signing tool or custody is built | `ApprovalPolicyTest`, `ReopenIT` |
| Platform fence client and shared opening verification | Implemented in `libs/platform` and wired into Wallet, Ledger, Transactions and Reconciliation | `ReopeningVerifierTest`, `FenceMonitorTest`, `ReopenIT`, two ArchUnit rules with controlled violations |
| Fence in the financial services: gates, admission triggers, epoch header, workers, intake last | Implemented in Wallet, Ledger, Transactions and Reconciliation. Reassertion and quarantine are built in the next row | `RecoveryFenceIT`, `FenceRaceIT`, `DatabaseGuaranteesIT`, the image gate |
| Recovery evidence of Reconciliation | Implemented: `POST /v1/reconciliation/recovery-runs` asks the control plane for a ticket and then states an `ebenyra-recovery-run/3` statement (`run/2` is still read, see the table above) to the evidence endpoint with the credential of the service. The stand-in control plane of the integration tests serves a numbering stand-in of the ticket endpoint and keeps the statement, and the test parses it with the real `SubmittedEvidence`; `RealQuarantineEvidenceIT` runs the real Reconciliation against the real control plane | `RecoveryEvidenceIT`, `RealQuarantineEvidenceIT`, `IncidentLifecycleIT` |
| Examined operations (ADR-024, slice H1-C; development level) | Implemented. Reassertion is complete only when the last pass is an `ebenyra-recovery-reassertion-pass/2` that examined every unfinished operation it began with and whose `ebenyra-recovery-operation/1` statements recompute its inventory digest, with none uncertain and every escalated operation escalated; at the freeze the newest run of each scope must have read exactly the pending operations that the pass left (`run/3`); the escalation of an unfinished operation (reason `UNFINISHED_`) is never cleared by a review (D5). A `pass/1` is refused for an incident with a declared restore. Migration V10. The evidence document gains `pass-inventories` and `operations` lines only when such statements exist | `EvidenceSetTest`, `SubmittedEvidenceTest`, `ControlDatabaseIT`, `IncidentLifecycleIT`, `LegacyRunMigrationIT`, `RealUnfinishedOperationIT` (real control plane, real services); see [ADR-024](ADR-024-unfinished-operation-recovery.md#slice-h1-c-as-built) |
| Database roles and the gate pool | Implemented in the sandbox: five roles per financial database and four for the control database, a restore role, a gate pool of its own, one grant migration per service, catalog test for `SECURITY DEFINER`, scripts that dump as `_backup` and restore as `dr_restore` (the live swap stays superuser) | `DatabasePrivilegesIT`, `ControlRolesIT`, `GateDatabaseTest`, the image gate |
| Scripts, drill, runbook, recovery metrics and alerts | Implemented for the sandbox: `scripts/dr/`, the drill in the image gate, [the runbook](../operations/disaster-recovery.md), `ebenyra_recovery_epoch`, `ebenyra_recovery_phase`, `ebenyra_recovery_lease_age_seconds` and `ebenyra_recovery_refusals_total{reason}` from the four financial services, four alerts (fenced for a minute, stale lease, epoch skew, refusals) and a dashboard panel, checked by the image gate. The control plane exports `ebenyra_recovery_watermark_regression_total{participant}` and `ebenyra_recovery_watermark_regression_active{participant}`, with the alert `RecoveryWatermarkRegression` and a dashboard panel; it exports no other metric of its own, and no tool signs an approval. Detection of a restore of the control plane database or of a rollback of the whole stack needs the trust anchor of ADR-023, which is not built | `FenceMonitorTest`, the image gate |

## Consequences and risks

- One more service and one more PostgreSQL to run.
- Once the services are fenced by it, an unreachable control plane will stop all money movement. That
  availability cost, the lease times and the other open points of the design are not decided by this
  record.
- The database guards bind the runtime role. The owner role runs migrations and could remove them.
  A compromised runtime role can still insert consistent rows and walk the phase graph; services
  must not trust a reopening without both approvals.
- The log chain covers the previous digest, kind and body, not the actor or time, and does not
  separate kind from body. It shows damage; it is not proof against whoever controls the database.
- The quiet period assumes that no database transaction of a service outlasts the configured
  transaction timeout. The services set it on their runtime role and connections, and the control plane
  refuses a smaller value, but a role that can reset it defeats the bound. It also assumes comparable clock
  rates.
- Evidence is accepted on the credential of the stating service; that service does not sign it.
- The authorities decide on evidence that the control plane shows them. They can compute its digest
  again, but not whether the services stated all of it.
- Whoever may submit can add refusal entries to the control log without limit.
- A root that configuration newly accepts cannot revoke until a trust document signed by it is
  registered.
- The control plane does not detect that its own database was restored to an earlier point.
- The key check refuses small-order and non-canonical keys by their bytes. It does no curve
  arithmetic, so a key with only a small-order component is not detected. Cryptography also cannot
  show that two keys are held by two people.
- A single sandbox instance. No high availability, backup, RPO or RTO claim; gates G3 and G6 stay
  open.

## Rollback

Nothing depends on the service yet, so reverting the change removes it. Its database is disposable
until a real trust document is registered. Migrations are forward only.

## Approval

Owner approval of the external recovery control plane and two-of-two signing. It is not a production,
custody or financial (G3) approval.

## Path note (2026-12-14, spec 008)

`SignedStatements`, `CanonicalStatement`, `LeaseStatement` and `ReopeningVerifier`, named above under `platform.core`,
are now in `common/java/common-recovery-trust` (`com.ebenyra.common.recoverytrust`). `FenceMonitor` and the rest of the
platform fence client are now in `infrastructure/recovery-admission/java`. `libs/platform` no longer exists on the
migration branch. The decisions are unchanged.
