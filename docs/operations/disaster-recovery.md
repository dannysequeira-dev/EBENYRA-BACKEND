# Disaster recovery of the financial databases

Status: **sandbox only, synthetic data.** This runbook describes what the repository builds
([ADR-019](../adr/ADR-019-recovery-architecture.md), [ADR-020](../adr/ADR-020-recovery-control-plane.md)) and
what it does not. It is not a production procedure, and nothing here is a recovery point objective (RPO), a
recovery time objective (RTO), a zero-data-loss guarantee or a production readiness claim. Gates G3 and G6
stay open.

## What exists and what does not

| Exists | Does not exist |
|---|---|
| Coordinated logical backup in a fixed order, restored into scratch databases to read its facts, with an `ebenyra-backup/3` manifest that also states the scopes of the set ([scripts](#scripts)); `ebenyra-backup/2` manifests stay readable and state none | Point-in-time recovery, continuous archiving, a backup scheduler, off-site or write-once storage |
| Registration of a backup set by one credential, and its verification by another that restores the dumps in scratch databases of its own, recomputes the report and attests the digest of its own report. The independence is that of procedure; both credentials are synthetic and held by the same sandbox, and nothing here is custody | A production signer or custody of the keys (KMS or HSM): **production signing is not built** |
| An incident, a declared restore, fencing of the four financial services, reassertion, quarantine, reconciliation evidence and a reopening that needs two approvals | A tool that holds or uses an authority key. Approvals are signed outside the system |
| Metrics, alerts and a dashboard panel for the fence, and a reaction to a watermark regression in the same epoch: the control plane refuses the lease, logs and counts it, and the service stays fenced ([Watermark regression](#watermark-regression)) | Detection of a restore within the last lease interval before the dump, of a restore of the control plane database, and of a rollback of the whole stack: all need the trust anchor of [ADR-023](../adr/ADR-023-watermark-trust-anchor.md), which is proposed and **not built** |
| Scheduled routine reconciliation, off by default, over the scopes that the deployment lists, one sweep at a time across instances, never a recovery run ([section](#scheduled-routine-reconciliation), [ADR-025](../adr/ADR-025-scheduled-routine-reconciliation.md)) | A scope inventory (a scope that is not listed is not examined), detection of an undeclared restore by a routine run, pacing by load |
| An anchor of control head commitments, off by default, with a **sandbox file adapter**; with it configured the control plane detects that its own database was restored or forked and gives no lease afterwards ([section](#anchor-of-control-head-commitments), [ADR-023](../adr/ADR-023-watermark-trust-anchor.md)) | A production anchor, the anchor sequence in the lease, a governed re-anchor. **Where no independent anchor is deployed, a restore of the control plane and a rollback of the whole stack are not detected** |
| A drill of the scripts in the sandbox, run by the image gate | Any drill with real approvals, real keys or production data |

Two keys are needed to reopen: a technical and a financial authority, under a trust document that two roots sign.
The system checks distinct principals, subjects and key material. It cannot prove that two people hold the two
keys; that rests on the custody of the keys, which is not decided.

## Guarantees and limits

- **Roll forward, never edit.** A restored owner is rolled forward by sending the steps that Transactions
  recorded again through the normal idempotent commands. Nothing edits a balance or a journal.
- **Never automatic.** Nothing creates, releases, reverses or compensates a financial obligation on its own. What an
  owner refuses, and what is older than derived identities, becomes an escalation for a person. What is lost or
  ambiguous may be quarantined, and only if the quarantine equals the one that the reconciliation run derived for that
  finding; the control plane refuses any other. A quarantined operation or reservation then refuses a decision that is
  not the recorded one. The quarantine is applied only after the control plane kept it. A lost effect of an operation
  that Transactions reports as done cannot be quarantined at all, and nothing completes it by itself: it needs reassertion
  to succeed, or a person. A quarantine is never removed. It can be **lifted** by a governed, append-only record
  (ADR-021, [below](#governed-lift-of-a-quarantine)), which changes the reported status and not the guard.
- **Not exactly once.** An effect that was admitted and committed before the fence is real. Owners deduplicate by
  derived identity. Effects that nobody retries and that no record explains are found by reconciliation, not
  prevented.
- **Within one epoch, a restore is detected only in one case.** A restore of a dump taken in the current epoch that nobody
  declares (a point-in-time restore, an ad-hoc dump) is detected when the watermark of that service, after the restore, is
  below the floor that the control plane signed for it in the epoch ([Watermark regression](#watermark-regression)). A restore
  whose dump was taken within the last lease interval before the restore, so that the restored counter is not below the
  floor, is not detected by that, and is found only by a reconciliation run, and no scheduler exists. A restore to an older
  epoch is detected by the gate. A restore of every database together with a rollback of the
  configuration, a restore of the control plane together with the financial databases, and loss of reconciliation
  evidence are not detected.
- **No arbitrary rollback detection.** There is no counter that detects an undeclared restore in general.
- **Dumps are not of one instant.** The services keep running during a backup. The order (Ledger, Wallet,
  Transactions, Reconciliation) and the manifest's consistency block say which owner operations the later dump of
  Transactions does not cover, and how many recorded ledger steps have no journal in the Ledger dump.
- **Data loss.** Whatever happened after the checkpoint and was not retried is lost unless an owner still holds it. There
  is no zero-data-loss claim. The recovery point is the age of the newest registered checkpoint, which no
  schedule keeps.
- **Availability.** A control plane that cannot be reached stops all money movement after the lease time (10 seconds in
  the sandbox). That is the chosen fail-closed cost. It is a single instance.
- **Legacy records.** Records from before derived identities (`identity_version` NULL, no intent fingerprint) cannot
  be verified by anything. They are never rewritten or sent again. They are escalated, quarantined as `LEGACY`, and
  appear in the evidence that the authorities sign. A `LEGACY` quarantine is evidence only: its subject is a random
  identifier that no new operation derives, so it blocks nothing. A retry of such an operation is a new operation under a
  derived identity. Reclassifying old rows whose identifier happens to be the derived one is not built.
- **Order of reassertion.** The steps are sent Ledger first and then Wallet, for every operation together, as the
  specification requires, and not in the order of each saga. For some sagas that reverses a precondition: a reversal
  journal that was recorded can be posted again and its Wallet hold then be denied. That is a visible, append-only
  divergence that needs a person (an escalation, then the review); it is not automatic creation of money, and nothing
  repairs it by itself.
- **What a run binds and carries.** The digest of a run binds the run, incident, epoch, mode, checkpoint sequence, scope,
  verdict, counters and every finding with its kind and quarantine proposal. It does not bind the control head or the
  digest of the checkpoint; the evidence document that the authorities sign binds both for the incident. A run states at
  most 5,000 findings; a run that finds more is `FAILED` and states none of them, which blocks the incident. Agreement of
  the gates that the owners report is not checked. The recovery checks run only in a recovery run: a routine run does not
  run them, so an undeclared restore within an epoch is found only when someone runs a recovery run, and none is
  scheduled.

- **Freezes while a database is restored.** A wallet freeze is admitted in every phase, `RESTORING` included, because it
  only protects and must never wait for a recovery. A freeze that lands in a database just before the restore replaces
  it is lost with the replaced data. The recovery run finds that (`FREEZE_REGRESSION`) and applies the freeze again. This
  is a known limit.
- **What a compromised role can and cannot do.** The runtime role of the control plane can do what its grants and the triggers
  allow: insert evidence, tickets and log entries within the rules, update the few columns that it holds. It can not change
  the limits, add a finding to a committed run, update or delete evidence, clear a watermark regression, create an object,
  disable a trigger or set `session_replication_role` (`FindingSlotIT`, `ControlDatabaseIT`, `WatermarkRegressionIT` assert
  the privileges and try each of these). The owner role, and the superuser of the cluster, can do what those roles can do:
  change the limits within their ceilings, disable a trigger, rewrite or delete rows, read every table. Nothing here
  prevents that, and no test claims otherwise. A holder of a service credential can do what that credential allows and no
  more; the Reconciliation credential can hold an incident ineligible, never authorize one.
- **Owner role.** The owner role of each database runs migrations. The guards of the fence (admission triggers,
  refusal of truncation, the gate triggers) stop mistakes and statements that were not meant; the owner can still drop or
  disable a trigger. That is not prevented here.
  The roles that are not the owner, and what the separation does and does not stop, are in
  [Database roles and threat model](#database-roles-and-threat-model).

## Database roles and threat model

Status: sandbox only, synthetic credentials, tested with the real roles in the sandbox cluster. Provisioned by
`deploy/postgres/init-service-dbs.sh`; the grants are in one migration per service (`wallet` V10, `ledger` V6,
`transactions` V12, `reconciliation` V11, `recovery-control` V13). Decision record: [ADR-020](../adr/ADR-020-recovery-control-plane.md),
section "Database roles and the gate pool".

### Roles

| Role (per database) | Used by | May | May not |
|---|---|---|---|
| `<svc>_owner` | Flyway, when a service starts | Create, alter and drop objects, grant, disable triggers, write any row | Nothing is enforced against it (see below) |
| `<svc>_app` | The runtime pool of the service | The reads and writes of its money tables that the grants and the triggers allow; read both gate tables; take the row lock of admission | Update the gate row, insert a gate event, truncate, alter, create (even temporary tables), disable a trigger, set `session_replication_role` |
| `<svc>_gate` (the four financial services only) | The gate pool, which only `FenceCoordinator` uses | Read the gate, update its five state columns, insert gate events | Read, write or lock any other table or sequence, delete or truncate the gate, change an event, create or alter anything |
| `<svc>_backup` | `pg_dump` in `scripts/dr`, and every read of a scratch copy | Connect, `SELECT` on every table and sequence, today and for tables that the owner creates later | Write anything, advance a sequence |
| `<svc>_ro` | Read-only operations (the scripts read the live gate phase and an operation count with it) | Connect, `SELECT` on every table; its default is a read-only transaction | Write anything, read a sequence |
| `dr_restore` (one role of the cluster of the four financial databases) | Restores a dump into a scratch database | `CREATEDB`; `SET ROLE` to each owner role without inheriting its rights, so a restore can create the objects as the owner | Connect to a live database, create a role, replace a live database while a session is open |
| `sandbox_admin` | Break-glass only: the swap of a live database during a restore, and the test harness | Everything (it is a superuser) | Nothing |

No role except `sandbox_admin` is a superuser, and none has `CREATEROLE`, `REPLICATION` or `BYPASSRLS`; only `dr_restore`
has `CREATEDB`. Nobody can connect to another service's database: `PUBLIC` has no `CONNECT`, and a role has it only on its
own database. The control plane has no `_gate` and no restore role: it is a separate cluster that the scripts never
restore, and it moves its state in the same transaction as its log entry, which two pools cannot split (migration V13).
The control plane has `control_backup` and `control_ro`.

The gate role exists because the recovery gate is the one row that a compromised runtime pool must not be able to move:
before this change the runtime role could write an open gate row and its event, and with the admission value that it can
state itself it could then write money tables during an incident. The services now move the gate through a second pool
(`ebenyra.gate-db.*`, `EBENYRA_DB_GATE_PASSWORD`) with no default: a service without the gate credential does not start,
and a service whose gate role is its runtime role does not start (`DatabasePrivilegesIT`).

One detail that cannot be removed: PostgreSQL requires `UPDATE` on at least one column of a table for `SELECT ... FOR
SHARE`, which admission uses to conflict with a change of the gate. The runtime role therefore holds `UPDATE` on the key
column `singleton` of the gate only, and a trigger refuses any update of the gate by a role that cannot update its real
columns. The grant is a lock and not a write; the test shows both the grant and the refusal.

### What the separation stops

- **SQL injection or a coding mistake in the runtime pool.** A statement that reaches the database through `<svc>_app`
  cannot move the gate, so the `FENCED` gate of an incident cannot be reopened by it, and the modes that need an open or a
  reasserting gate (`REGULAR`, `INTAKE`, `REASSERT`, `RESOLVE`) cannot be claimed into effect by hand while the gate is
  `FENCED`. It cannot write a gate event, truncate or alter a table, create a function or a temporary table that shadows a
  gate table, or turn off a trigger. Not covered by the gate: the modes that the triggers admit in every phase
  (`FREEZE`, `RECORD`, `RECONCILE`, `QUARANTINE`) can still be claimed by hand, for the tables whose triggers list them.
- **A mistake in the gate code.** The gate role cannot touch a money table or a sequence, so a faulty coordinator cannot
  change a balance.
- **A mistake in a backup or an operational query.** `_backup` and `_ro` cannot write, and the read-only role starts every
  transaction read-only (a default that a session can reset, so the refusal that matters is the missing right).
- **A function that runs with another role's rights.** No function of any service schema is `SECURITY DEFINER`, and a
  catalog test fails if one appears. The audit of every migration, test and script found one `SECURITY DEFINER` function
  in the history, the trigger of recovery-control V9, which V11 replaced by an invoker-rights trigger with a fixed search
  path; Reconciliation V9 (the freeze baseline) defines no function with it, and neither does any other migration. A future exception needs an
  entry in the test with a pinned `search_path`, no `EXECUTE` for `PUBLIC` and a test of its own. The owner prefers invoker
  rights, and none is justified now.

### What it does not stop

- **Code execution inside a service process.** The process holds the runtime credential and the gate credential, and it also
  holds the owner credential, because Flyway runs inside it at start-up (`EBENYRA_DB_OWNER_PASSWORD`). Whoever runs code
  there can do everything any of the three roles can. A migration job apart from the service, so that the process would hold
  no owner credential, is not built.
- **The admission value.** `ebenyra.admission` is a custom setting that any session can set, so the runtime role can state
  an admission itself. The gate row, which it cannot change, decides what that claim is worth while the gate is not
  `OPEN`; while the gate is `OPEN` the runtime role can write what its grants and triggers allow, with or without admission. The admission triggers
  stop a path that was forgotten, not a hostile runtime role.
- **Resetting session settings.** The runtime role can reset `transaction_timeout`, `statement_timeout` and
  `lock_timeout` in its session. A session can hold the row lock of the gate for longer than 5 seconds and so keep the
  gate role's update waiting (it fails after its own lock timeout of 3 seconds). That denies a change of the gate; the
  lease still ends admissions of the service's own code. This role boundary does not defend against the availability of
  the gate.
- **Owners.** The owner role can disable or drop triggers, rewrite or delete rows of append-only tables after doing so,
  grant itself or others anything, and move the gate. The guards stop mistakes and statements that were not meant.
- **A superuser** (the sandbox administrator). It bypasses every privilege and trigger (`session_replication_role`,
  `ALTER TABLE ... DISABLE TRIGGER`), runs programs on the database server (`COPY ... TO PROGRAM`, which the test harness
  uses), reads and writes any file the server can, and creates roles. Nothing here limits it.
- **The restore role.** `dr_restore` cannot connect to a live database or replace one that has sessions, but it may become
  an owner role (`SET ROLE`, without inheritance), and as an owner it can drop a live database that nobody is connected to,
  which is the state during a restore. Its separation is that nothing uses it by accident, not a boundary against its
  holder.
- **A fully compromised database administrator.** No claim is made against one. The superuser can alter every guard in
  this document, the dumps are not encrypted or signed, and the manifest is verified by the same cluster.
- **Authentication.** The sandbox image trusts local connections, so the scripts and tests exercise the privileges of the
  roles and not their passwords. The credentials are synthetic and public. A deployment would need password or certificate
  authentication, a `pg_hba` policy, and credentials held by their workloads; none of that is built.
- **Confidentiality.** `_backup` and `_ro` read every row. There is no column masking, and the dumps are plaintext.
- **One cluster for four databases.** The four financial databases share a cluster, a superuser and the restore role, as
  before. A private database per service is per database, not per cluster.

### Backup and restore with these roles

| Step | Role | Superuser needed? |
|---|---|---|
| Dump of one database | `<svc>_backup` | No (`pg_dump`, `--format=custom`, tested) |
| Create a scratch database | `dr_restore` (`CREATE DATABASE ... OWNER <svc>_owner`) | No |
| Restore the dump into it | `dr_restore`, `pg_restore --role=<svc>_owner --exit-on-error` | No |
| Read every fact of a copy | `<svc>_backup`, which also shows that the restored grants let it read every table | No |
| Drop a scratch database | `dr_restore` after `SET ROLE <svc>_owner`, without `FORCE` (which needs the right to end other roles' sessions), waiting for the last read to end | No |
| Replace the live database with a checked copy (`DROP DATABASE`, `RENAME`, the `CONNECT` grants) | `sandbox_admin` | **Yes, break-glass** |

The swap needs a role that may end the sessions of the runtime roles, rename databases and grant `CONNECT`, and no
narrower role of this design may. The scripts say so where they do it. The control plane database is dumped by
`control_backup` in `ControlRolesIT` and restored there by its administrator, because the control cluster provisions no
restore role; no script restores it, and a restore of it is detected only against an anchor ([ADR-023](../adr/ADR-023-watermark-trust-anchor.md)), which is built at development level and off by default.

## Outbox natural key (RB-7)

Wallet V11, Ledger V7, Transactions V14 and Reconciliation V13 make `(aggregate_id, event_type, aggregate_version)`
unique. Take a new coordinated set after migrating. A set of the earlier schema migrates when its services start; if a
database holds two facts with one key, the migration fails as a whole, the service does not start and no row is changed.
Keep it closed and examine the rows. Before swapping in an older set, this read on the scratch copy must return nothing:
`SELECT aggregate_id, event_type, aggregate_version FROM outbox_event GROUP BY 1, 2, 3 HAVING count(*) > 1`.

## Scripts

All scripts are in `scripts/dr/`. They use the synthetic credentials of the sandbox and hold no key.
Dumps are made by the `<svc>_backup` roles, scratch copies by `dr_restore`, every read of a copy by `<svc>_backup`, and
the live gate phase is read by `<svc>_ro`; only the replacement of a live database during a restore uses the sandbox
superuser, as a break-glass step (see [Database roles and threat model](#database-roles-and-threat-model)).

| Script | What it does |
|---|---|
| `backup-coordinated.sh <project> <dir>` | Dumps Ledger, Wallet, Transactions and Reconciliation in that order, restores each dump into a scratch database, reads every fact of the manifest from the copy (migration, gate, watermark, and a fingerprint of the rows of every table, the definition of every function and trigger, the privileges and the sequence positions), compares operation identifiers as files, reads the scopes (`tenant.book`) that the scratch copies of Ledger, Wallet and Transactions hold with the statements of `scripts/dr/scopes.sql`, and writes `manifest.json` (an `ebenyra-backup/3` manifest in the one canonical encoding, with `expectedScopes`) and its digest. It refuses a deployment whose gate is not open, gates of different epochs, a name that would need escaping, and a set whose owner operations are not in the Transactions dump. On any failure it removes the dumps of the run, which are not encrypted |
| `register-checkpoint.sh <project> <dir>` | Registers the manifest with `backup-registrar`. It does not verify |
| `verify-backup.sh <project> <dir>` | With `backup-verifier` only: checks the manifest and every dump against it, restores every dump into scratch databases of its own, compares each restored fact with the manifest, reads the scopes again with the same statements from its own scratch copies and refuses unless the manifest states exactly those (`expectedScopes`; a second-format manifest states none and is verified as before), recomputes the verification report and attests the digest of its report. The control plane keeps the attestation only if that digest equals the one in the manifest (`VERIFICATION_MISMATCH`), and the registrar cannot attest (403: it lacks the permission, and the rule `SEPARATION_REQUIRED` would refuse it too) |
| `restore-coordinated.sh <project> <dir> <checkpoint sequence> <databases>` | Refuses unless the manifest is the set that the control plane registered at that sequence, the control plane is `FENCED` or `RESTORING` and its incident declared that very checkpoint (sequence and digest), and every dump matches the manifest. It restores each database into a temporary one, checks the restored facts against the manifest, and only then replaces the database (rename). After the services start it waits until no gate is `OPEN`. `EBENYRA_DR_ALLOW_OPEN=yes` (a drill of an open sandbox) is accepted only when the script and the control plane both say `sandbox` and `local-sandbox`, and skips the declaration check only |
| `dr-drill.sh <project>` | Runs the above against an open sandbox and checks the refusals, each by its status and code: a manifest that is not canonical (`MALFORMED_MANIFEST`), the registrar verifying (403, which has no body), an attestation of another report (`VERIFICATION_MISMATCH`), a set with a changed dump (not verified), a set whose scope list is not what its restored copies hold (not verified, with the reason checked), a restore while open, of an unregistered checkpoint, of a set that is not the registered one, and the drill switch outside the sandbox. It then restores the Transactions database; the restore script reports that it compared the restored copy (data, function and trigger definitions, privileges, sequence positions) with the manifest before replacing the database. The drill does not compare the live database afterwards: the services write to their gate when they start, so it is no longer identical. Run by `scripts/check-images.sh` right after the sandbox is opened, because the smoke checks that follow write to the owners without Transactions, which a coordinated backup refuses. The shipped Transactions artifact accepts no intent, so the drill proves the procedure on a set without operations, not the content of a busy one. It proves nothing about what the fingerprint does not cover |

Control-plane initialization of the sandbox (trust document, first epoch, opening) is `scripts/recovery-bootstrap`,
which generates its keys at run time. The approval statements that the authorities sign are rendered and verified by
the control plane (`GET /v1/recovery-control/incidents/{id}/binding` returns the fields and the evidence bundle, from
which an authority computes the digest again). There is no tool that signs: signing with a file key exists only in the
bootstrap of the sandbox, and a production signer is not built.

Sandbox credential separation. The bootstrap writes each key to a directory of its own (`state/`, `roots/<role>/`,
`authorities/<role>/`, with `public/` and `work/` for what is not secret) and the control plane mounts only `state/`, so
it cannot read a root or an authority key. Every step of the bootstrap loads only the key or credential it needs, and
`scripts/check-images.sh` runs each in a container that mounts only that. The evidence of Transactions and Reconciliation
is the exception: the `stand-in-evidence` step states a reassertion pass (`pass/2`, with an empty inventory) and a passed `run/3` (no pending operation; it asks for a ticket first) with the credentials of
those two services, which is a sandbox stand-in and not their real evidence (no shipped sandbox credential may start a
restore reassertion). The control plane cannot distinguish the stand-in
from the services. The person who runs the sandbox still owns every file, so this is separation between steps, not two
holders. Production custody (KMS or HSM, a signer per authority, each workload holding its own credential) is not built.
The keys are still generated when the sandbox runs and never stored in the repository.

## Procedure

1. **Back up.** `sh scripts/dr/backup-coordinated.sh <project> <dir>`, then
   `sh scripts/dr/register-checkpoint.sh <project> <dir>` and `sh scripts/dr/verify-backup.sh <project> <dir>`. A backup never changes the epoch. Keep the directory
   outside the failure domain; no such storage is selected.
2. **Decide to recover.** A person with `recovery-control:initiate` opens an incident
   (`POST /v1/recovery-control/incidents`). That advances the epoch and fences every service. Fencing is the safe
   direction and one actor suffices. A service that never learns of it runs out of lease and fences itself.
3. **Wait for `FENCED`.** The control plane declares it only after every service has acknowledged a fenced gate and the
   lease time plus the transaction timeout plus two seconds have passed. Check the metric
   `ebenyra_recovery_phase` and the alert `RecoveryFenced`.
4. **Declare the restore.** `POST .../incidents/{id}/restore-declaration` with the registered checkpoint sequence and the
   restored services (or sequence 0 and none). A restore that is not declared is not a recovery. The declaration may
   also carry `scopes`, a list of `tenant.book` scopes (each up to 80 letters, digits and `. _ + -`, at most 200). With
   it, the incident can be authorized only when every listed scope has a counting newest run (step 7). The list is
   refused when it is empty, repeats a scope, holds something that is not a scope, or accompanies a restore of nothing,
   and it cannot change afterwards (a second declaration with another list is `RECOVERY_PHASE_BLOCKED`). It is written
   into the evidence document as a `scopes=` line, so both authorities attest it. **It is the operator's own list. It
   does not show that it names every scope that exists, and it does not close known limit N3.** It can only **add** to
   what a backup manifest states: when the declared checkpoint is an `ebenyra-backup/3` manifest, every scope in its
   `expectedScopes` is required whatever the list says, and the incident view shows them as `expectedScopes` with the
   `scopeBasis` (`MANIFEST`, `FLOOR` or `NONE`, see [Scope coverage](#scope-coverage-n3)). The view says `scopeCoverage`
   `VERIFIED_FROM_MANIFEST`, `DECLARED_ONLY` or `UNKNOWN_LEGACY`; read it before authorizing anything.
5. **Restore the data.** `sh scripts/dr/restore-coordinated.sh <project> <dir> <checkpoint sequence> <databases>`. Restore the control plane
   never together with a financial database.
6. **Reassert.** The control plane moves to `RESTORING` and then `REASSERTING` once every gate is ready.
   `POST /v1/money/restore/reassertions` (permission `money:restore:reassert`, held by no shipped credential) sends the
   recorded steps again, Ledger first, until a pass applies nothing new and has nothing left to retry. The incident must be
   the one of the current epoch (`INCIDENT_MISMATCH` otherwise, before anything is written). Without a tenant and a book it
   reasserts the whole deployment and needs the further permission `money:restore:reassert:all`; the control plane lets the
   incident leave reassertion only after a final pass over `ALL` scopes, so a pass over one scope never counts. A step
   that got no answer (no response, a server error) is retried and is never an escalation. A refusal is retried while
   the pass still progressed, because an effect that one step restored may be the precondition of the next, and is
   escalated only by a pass that made no progress. An escalation that a later pass made unnecessary is superseded by an
   appended resolution (nothing is deleted). The report says `retrying`: while it is above zero, call again. Read its
   report: `escalations` (those that stand) must be reviewed by a person; `evidenceKept` must be true. If it is
   interrupted, call it again: it resumes with the next pass. Two calls for one incident run one after the other. "A pass
   that applies nothing new" counts a step as applied the first time that an owner acknowledges it in this incident,
   whether the owner newly applied it or already held it.

   Each pass then also **resolves the operations that were unfinished at the checkpoint** ([ADR-024](../adr/ADR-024-unfinished-operation-recovery.md),
   slice H1-B). It takes the inventory of every operation without a final outcome of the covered scope, reads from the
   owner of each step, read only, what the owner holds under the original command key, and writes what that proves in one
   transaction per operation, under a compare-and-set, as the admission mode `RESOLVE`. It sends nothing to an owner: no
   effect, no hold, no binding. An operation whose steps the owners confirm (a lost acknowledgment) is finished as
   `SUCCEEDED` with its normal terminal event; a stored refusal of the very first hold or binding, with no other effect
   of the operation, is rejected by the rule that the saga already applies; everything else is recorded in
   `restore_operation` and escalated for a person (`UNFINISHED_UNDISPATCHED`, `UNFINISHED_MISSING_RECEIPT_UNCERTAIN`,
   `UNFINISHED_IDENTITY_CONFLICT`, `UNFINISHED_REFUSAL_AFTER_EFFECT`, `UNFINISHED_COMPETING_DECISION`,
   `UNFINISHED_LEGACY`). **The absence of a receipt is not proof that an effect did not happen**, for example when an owner
   was restored to before it: such an operation is escalated, never sent and never rejected. A quarantined or
   recovery-blocked operation is recorded and left as it is. An owner that cannot be read is retried, and the pass is not
   settled while any operation was not examined or could not be read. The report adds `inventoryCount`, `examined` and
   `unfinishedAfter` (of the last pass); an escalated operation is examined and still counted in `unfinishedAfter`, so
   read it as well as `settled`. A denial of a reasserted step that the Wallet answers as `REASSERT_DEFERRED` is now a refusal that
   escalates, and is no longer retried for twelve passes.

   Since slice H1-C each pass is stated to the control plane as `ebenyra-recovery-reassertion-pass/2` and one
   `ebenyra-recovery-operation/1` for every operation that it examined (class, step before and after, digest of the owner
   answers). **The control plane no longer takes "no recorded step remains" as the end of reassertion.** It leaves
   `REASSERTING` only when the last pass is a `pass/2` that examined every operation it began with, the operations that
   the pass states recompute its inventory digest, none is uncertain, the pass moved nothing, and every operation that
   Transactions escalated has its escalation standing. A `pass/1` (an earlier Transactions) is refused with
   `EVIDENCE_INCOMPLETE` for an incident with a declared restore: update Transactions and reassert again. **An
   escalation of an unfinished operation (reason `UNFINISHED_...`) is never cleared by an operator review**: the review is
   kept as a record and the incident stays ineligible (`EVIDENCE_INCOMPLETE`, "a review never clears it") until a later
   pass records the operation as finished or rejected, or until a new incident is started from another checkpoint. If the
   control plane refuses with the name of an operation, find it in `restore_operation` and in `recovery_escalation` of
   Transactions, and look at its owners before deciding anything; recovery never sends it.
7. **Reconcile.** In `RECONCILING`, `POST /v1/reconciliation/recovery-runs` for every scope with the incident and the
   checkpoint. Without a declared list and without a manifest that states scopes (`scopeCoverage` `UNKNOWN_LEGACY`) which scopes are
   run is the operator's choice, and nothing checks that every scope that exists was run (known limit N3 below). With
   required scopes (the expected scopes of a manifest and the declared list together), a ticket or a run
   for a scope outside them is refused (`SCOPE_UNEXPECTED`, 409), and the incident cannot be frozen until every required
   scope has a newest run (by run sequence) that counts for the declared checkpoint and this epoch
   (`SCOPE_NOT_EXAMINED`, 409; the same code for a scope that nobody ran and for one whose newest run is stale or only
   a legacy run). Read the findings. `UNKNOWN_OPERATION`, `INTENT_MISMATCH`, `MISSING_EFFECT`, `FREEZE_REGRESSION` and the
   others freeze their wallet. A lost freeze is applied again by the run itself. A run is never `PASSED` with a finding,
   unfinished or blocked work, an unreadable source, a wallet that Transactions records (with an operation that has a step
   receipt or was not rejected; a wallet is passed over only if the Wallet forgot it, the Ledger has no account for it and
   every operation for it was rejected without a receipt) and the Wallet does not list, or a changed epoch. A run that left any wallet
   unexamined (inconclusive, in flight or blocked) is `INCONCLUSIVE` even when other wallets have findings: its
   findings stay recorded and their wallets frozen, but they cannot be quarantined, and only a later run that
   examines every wallet can lead to authorization. Each run first asks the control plane for a ticket of its scope and
   states it (`run-sequence`) with the counters of the run and the pending operations that it read for the scope
   (`pending-operations` and its digest, `ebenyra-recovery-run/3`). At the freeze the control plane compares them with the
   operations that the last pass left unfinished in that scope: a run that read others, or a `run/2` (an earlier
   Reconciliation, which states none), is `EVIDENCE_INCOMPLETE`; run again. The newest run of a scope is the
   one with the highest ticket, never the one that arrived last: a run whose ticket is no longer the highest is refused
   (`RUN_SUPERSEDED`, `evidenceKept` false, receipt `REFUSED_409`), and so is a finding identifier that another scope
   already stated in the incident (`FINDING_ID_REUSED`). A run that could get no ticket is `FAILED`, states nothing
   (`evidenceReceipt` `NO_TICKET`) and never counts. Only one recovery run of an incident and a scope runs at a time
   (`RECOVERY_RUN_IN_PROGRESS`, 409). A run is bound to the incident and epoch of the lease: one that names another
   incident is refused (`INCIDENT_MISMATCH`, 409), and `RECOVERY_EPOCH_MISMATCH` asks for a repeat. A run whose epoch
   passes while it runs ends `FAILED`, and it states nothing (`evidenceReceipt` `EPOCH_CHANGED`); run again. A `run/1` statement that an earlier control plane kept is a legacy run and never
   counts: run again. If `evidenceKept` is false the control plane did not keep the statement: run again. That is a new
   run with its own ticket and statement; the earlier one stays in the database of Reconciliation only.
8. **Quarantine and review.** For each finding of the newest run of a scope (a run with discrepancies) that shows a
   `quarantineProposal`, `POST /v1/money/restore/quarantine` with the tenant and book of the scope and exactly that
   proposal (category, subject, expected operation, intent fingerprint). Only while the incident reconciles. A finding
   of an older, failed or inconclusive run, a subject that already has another kept quarantine, and a finding without
   a proposal cannot be quarantined: reassert again and run again. A quarantine counts only once Transactions has
   stated that it applied it. An operator reviews each escalation (an `escalation-review` statement; its disposition
   is free text of the operator and nothing checks it). New evidence voids pending approvals.
   To end a quarantine whose operation later completed by its recorded intent, see
   [Governed lift of a quarantine](#governed-lift-of-a-quarantine); it needs a later incident that reconciles.
9. **Authorize.** When the evidence is complete the incident is `AWAITING_AUTHORIZATION` and its digest is frozen. Each
   authority recomputes the digest from the binding, signs an approval outside the system and submits it. Two
   approvals from two principals, subjects and keys are needed.
10. **Reopen.** `POST .../incidents/{id}/reopen` with `recovery-control:operate`. The owners open first; intake opens
    last. Each service verifies both approvals against its own roots.
11. **Afterwards.** Take a new backup and register it. Raise the epoch floor of every service ([below](#after-the-first-reopening)). Record the real results.

### After the first reopening

Once the deployment has been opened in epoch 1 or later, raise `EBENYRA_RECOVERY_EPOCH_FLOOR` in the configuration of
every financial service to the epoch that was opened, leave `EBENYRA_RECOVERY_ALLOW_LEGACY` unset (false), and restart
the services. Do the same after each later reopening. The reason: a service forgets the leases it held when it restarts,
and its gate row and event table live in a database that a restore can set back. A database restored to before epoch 1,
under a control plane that is itself at epoch 0, would otherwise let a service configured for the legacy state accept it
again. The configured floor is the one memory that a restore of a database cannot touch; with it at 1 or more a service
refuses the legacy state whatever its database says. A service also refuses the legacy state when the event table of its
gate shows an epoch from 1. The floor is a deployment decision made by an operator and nothing raises it automatically.

### If it is interrupted

Phases persist. A control plane that restarts resumes at its phase. A service that restarts keeps its gate and gets no
lease until it verifies one. Reassertion resumes from its kept passes. What a reassertion states (steps, escalations,
supersessions and passes) is stated again by its next call; the statement of a recovery run is not, because the next
call is a new run. A quarantine is applied only after the control plane kept it and is then stated as applied, so
calling the quarantine command again with the same findings completes an interruption between the steps. Nothing
forces that second call and nothing detects that it was not made, except that the incident then cannot be frozen
for authorization. A reopening that fails is refused and entered in the control log; nothing opens by itself.

### Watermark regression

Each service reports `nextval('recovery_watermark')` with every lease request, so its counter moves on at every request. The
control plane keeps the highest value that an open gate of the open epoch reported, per service and epoch (the floor, signed
in the lease). Three cases are different, and only the second is decided by the control plane:

| Case | What happens | Detected |
|---|---|---|
| 1. A gate of an **older epoch** reports a low value | The lease states the current epoch; the service's gate and its admission refuse an older gate. The report raises no floor and is not a regression | Not a regression; refused by admission |
| 2. **The same epoch, a reported value below the floor** of that service | The control plane refuses the lease with `409 RECOVERY_WATERMARK_REGRESSION`, keeps the regression on the watermark row of that service and epoch, appends a `WATERMARK_REGRESSION` control log entry (service, epoch, reported, floor) and counts it. The service removes its lease and keeps no lease of that epoch or an earlier one, whatever answers later | **Yes** |
| 3. **The same epoch, an undeclared restore within the last lease interval before the dump** | The restored counter is at or above the floor, so nothing is below anything that was signed | **No.** This is a limit, not a guarantee |

How it behaves:

- **It persists.** The regression is a row property and is never cleared in its epoch, even after the restored counter has
  caught up with the old floor. The next epoch has a floor of its own: a new incident, or a declared restore that reopens in
  a new epoch, ends it. The log entry and the row stay as evidence. The service keeps no lease until a lease of a later
  epoch arrives (a restart does not clear it, because the control plane refuses it again).
- **No incident starts by itself.** The control plane cannot tell a restore from a fault, so a person decides. The service is
  fenced from money work; the other services are not.
- **The control log is not flooded.** A restored counter moves with every request, so no two reports are alike. The log gets the
  first report and then at most one entry per 15 minutes for the same service and epoch; the row counts every refused report
  and keeps the first and the latest. The counter below counts every refused request.
- **What to do.** Treat it as an undeclared restore of that service. Open an incident (step 2), restore the whole set from a
  registered checkpoint and declare it. Do not clear the row by SQL: the database refuses it.
- **Limits.** Detection needs the control plane database to be intact: a restore of that database, a rollback of the whole
  stack, and an undeclared restore within the last lease interval before the dump are not detected by this mechanism. A restore of
  the control plane database is detected against the anchor of [ADR-023](../adr/ADR-023-watermark-trust-anchor.md) when one is
  configured ([below](#anchor-of-control-head-commitments)); only a sandbox adapter exists, so nothing here claims arbitrary
  rollback detection. The stand-in control plane of the integration tests does not implement the refusal; the real one does.

| Metric (control plane) | Meaning |
|---|---|
| `ebenyra_recovery_watermark_regression_total{participant}` | Lease requests refused for a regression |
| `ebenyra_recovery_watermark_regression_active{participant}` | 1 from the latest refused request until a lease is issued to that service again. In memory: 0 after a restart of the control plane until the service asks again, which it does within its interval |

The label is `participant`, not `service`, because the scrape already labels every series of the control plane
`service="recovery-control"` and a second `service` label would be renamed `exported_service`.

| Alert | Fires when | Severity |
|---|---|---|
| `RecoveryFenced` | a service has not been open for a minute | critical |
| `RecoveryLeaseStale` | a lease is older than 30 seconds or absent | critical |
| `RecoveryEpochSkew` | the services are in different epochs | warning |
| `RecoveryRefusals` | a service refused work because of the fence | warning |
| `RecoveryWatermarkRegression` | `ebenyra_recovery_watermark_regression_active == 1` for a participant | critical |

The Grafana panel "Recovery watermark regression" shows both series.

### If the control plane fails

Every service refuses money work after the lease time (alert `RecoveryLeaseStale`). Restore the control plane from its
own backup, never with a financial database. It does not detect that its own database was restored to an earlier point,
and a control plane restored to an earlier point also forgets the floors and the regressions that it had kept, so a
regression that it had found is not found again until the services report above the lower floors. With the anchor of ADR-023
configured, the restored control plane sees that the anchor is ahead of its log and gives no lease at all (see
[Anchor of control head commitments](#anchor-of-control-head-commitments)); without it nothing detects the restore. A control
plane restored behind a reopening leaves the services fenced until a new incident reopens them. There is no tool to
re-anchor a control plane after a legitimate restore: the governed re-anchor is documented and not built.

## Keys, rotation and revocation

- **Approval keys.** Rotate by registering a new trust document (version + 1, signed by both roots) that adds a key
  version. A key digest is never reused.
- **Revocation.** `POST /v1/recovery-control/revocations`, signed by the key itself or by a root. It takes effect at once,
  voids pending approvals of that key and, for `COMPROMISED`, the other pending approval of the incident. If the key took
  part in the reopening of the open epoch, a new incident starts. Services never see a revocation: a compromised key that
  was used in an opening is answered by that new incident, which fences every service. A person who leaves needs a trust
  document that drops all of their key versions, as well as a revocation of the one that is known.
- **Trust roots.** A root rotation announces `next-roots` in the current document, signed by the old roots. Operators
  add the new fingerprints next to the old in the configuration of the control plane and of every service, then register
  a document that the new roots sign, then remove the old. **Emergency revocation of a root** is not a revocation:
  a root can only be replaced through that rotation, which needs both current roots. The loss of a root, and the
  re-anchoring of a control plane, need a ceremony that is not built and an owner decision (custody of keys).
- **State key.** The signing key of the control plane's leases is a file in the sandbox. A production custody (KMS or HSM)
  is not selected and not built; the service refuses to start outside the sandbox.

## Verification and reopening criteria

A deployment is reopened only when all of these hold, each shown by evidence in the control plane:

- a checkpoint is registered and its restore declared;
- the last reassertion pass applied nothing new and lists every escalation that stands, and each is reviewed;
- for every scope that has a recovery run in the incident, the newest run passed, or it has discrepancies and every
  one of its findings is quarantined by exactly the quarantine that the run proposed, and Transactions stated that
  each kept quarantine was applied; a newest run that is inconclusive or failed never counts;
- both approvals bind the incident, the epoch, the checkpoint, the evidence digest and the control head, and verify against
  the roots in the configuration of each service.

When the restore declared a scope list, every scope in it also needs a newest run that counts for the declared
checkpoint and the epoch of the incident, and no run exists for a scope outside it. The authorities judge whether the
scopes covered are all the scopes that exist; the control plane cannot know them, and a declared list is the operator's
own. Without a declared list "every scope" above means every scope that has a run: a scope that nobody ran is not
seen.

A limit on the evidence of one incident that was exceeded (see [Evidence limits](#evidence-limits)) makes the incident
ineligible for good: it cannot be frozen or reopened, and a new incident is needed.

### Choices that nothing checks

The operator supplies these, and the control plane and the scripts accept them as stated: which scopes are run (and, when a list is declared, which scopes are on it),
which databases the restore script replaces (the declaration of the restored services is not compared with what was
done), and the disposition of an escalation review.

### Evidence limits

An incident cannot grow without bound. The control plane refuses evidence that would exceed one of these limits, and the
database counts the same limits again in a trigger (migrations V7 and V12). **These are technical limits that bound the
work and the storage of the control plane. They are not business rules. The owner approved the defaults below as
provisional values; they are not service levels, and the owner still decides them before any real use.**

| Limit | Default | Hard ceiling | Setting | What it counts |
|---|---|---|---|---|
| Runs kept per incident and scope | 20 | 100 | `EBENYRA_RECOVERY_EVIDENCE_MAX_RUNS_PER_SCOPE` | `run/2` and `run/3` statements of one scope, superseded runs included |
| Bytes kept per incident | 64 MiB | 256 MiB | `EBENYRA_RECOVERY_EVIDENCE_MAX_BYTES_PER_INCIDENT` (at least 1 MiB) | the bytes of every kept statement |
| Findings stated per incident | 200,000 | 1,000,000 | `EBENYRA_RECOVERY_EVIDENCE_MAX_FINDINGS_PER_INCIDENT` | the findings of every kept run, a finding that several runs state counted once for each |
| One statement | 1 MiB | 1 MiB | fixed | the parser, the database (`body_bytes`) and the endpoint (Base64 text of at most 1,398,104 characters) |
| Operations of one pass, pending operations of one run | 100,000 | 100,000 | not configurable (`EvidenceLimits.MAX_OPERATIONS`) | each operation is a statement of its own and also counts against the bytes of the incident; a run that read more is `FAILED` |
| Outstanding tickets of one scope | 5 | 20 | `EBENYRA_RECOVERY_TICKETS_MAX_OUTSTANDING_PER_SCOPE` | tickets above the newest kept run of the scope (see [Run tickets](#run-tickets-and-abandoned-tickets)) |
| Tickets one scope of one incident ever takes | 100 | 500 | `EBENYRA_RECOVERY_TICKETS_MAX_PER_SCOPE` | every ticket, kept or not |

**Where the database reads them.** Not from a setting that the runtime role can change. Since migration V12 the limits are
the one row of the table `recovery_limits`, which the owner role owns and the runtime role (`control_app`) can only read
(`SELECT`; no insert, update, delete or truncate: `ControlDatabaseIT.theRuntimeRoleCanNeitherChangeTheLimitsNorLiftThemWithASessionSetting`).
The earlier session settings (`ebenyra.evidence_max_*`) are no longer read at all: a test sets one to 100 and the trigger
still refuses the third run of a scope limited to two. The row is written by the owner role when the migrations run (the
`afterMigrate` callback of the migration location) from the configuration that the control plane validated on start, so
that the application and the database hold the same numbers at every start (`BoundedEvidenceIT.theLimitsOfTheDatabaseAre...`
changes the configuration, restarts, and compares the table with the application's own limits).

**Configuration that could switch a protection off stops the start.** A value that is not a positive integer, a value above
its hard ceiling, a byte limit below the largest statement (1 MiB) and more outstanding tickets than the total are all
refused by the application before it migrates anything (`RecoveryControlPropertiesTest`, `TicketHardeningIT.aConfiguration...`
starts the service with twelve such values and each fails), and the table refuses them again with CHECK constraints
whoever writes them, the owner included. The ceilings are the same numbers in code and in the table, and a test states each
exactly and one more.

**What a breach does.** A submission that would exceed one of the evidence limits is refused with `EVIDENCE_LIMIT` (409),
is not kept, and is entered in the control log (`EVIDENCE_LIMIT`, with the incident, the limit, the scope and the digest of
what was submitted, and no statement) and in the table `evidence_limit_breach`. The incident can then never be frozen or
reopened: eligibility refuses it with `EVIDENCE_LIMIT`. This is deliberate. A run that Reconciliation stated and the control
plane refused is not in the evidence, so without this an older passed run could stand as the newest and the incident could
become eligible although a later run found a discrepancy. A submission that was already kept is recognised again and is
never refused.

**What an operator does when a limit is reached.** Nothing deletes evidence, and nothing lifts a limit for an incident that
reached it: no endpoint and no setting makes it eligible again.

1. Do not raise the limit to get past it. Raising a limit and restarting does not clear the breach: the incident stays
   ineligible, because the refused evidence is not in it.
2. Read the entry `EVIDENCE_LIMIT` of the control log (which limit, which scope) and decide why the incident grew: a
   repair loop that ran again after every change (runs), runs of very large scopes (bytes, findings), or a fault.
3. Start a new incident (a new epoch) from the registered checkpoint that suits, and run the recovery from there. The old
   incident and its evidence stay as they are, as the record.
4. If the limits are too small for the real workload, change the configuration deliberately (a decision of the owner, within
   the ceilings), restart the control plane, and start the new incident under it. A lowered limit never reduces what an
   earlier incident holds.

**Storage of an incident.** Every kept statement is also in the control log, whole, once (`EVIDENCE_KEPT`). That copy is
bounded one to one by the same byte limit, because it is written in the transaction that keeps the statement and a refused
or repeated statement writes none: the log of an incident holds as many bytes of statements as `incident_evidence` does
(`BoundedEvidenceIT.theControlLogCopyOfTheStatementsIsBounded...` compares the sums and shows that a refusal copies nothing
and that its own entry is under 1 KiB). The byte limit counts the evidence rows and not the log copy, so an incident takes at
most twice its byte limit (128 MiB by default, 512 MiB at the ceiling) plus small entries (tickets, refusals, approvals).

**The binding that an authority is shown** holds every statement in Base64, so it is at most a third larger than the bytes
that an incident keeps, plus a document of a few hundred bytes for each run. It is bounded by the byte limit. If the limit was
lowered below what an incident holds, the binding is refused with `BINDING_TOO_LARGE` (409) and never cut short
(`BoundedEvidenceIT`: an incident with most of a 1 MiB limit is served and its response is exactly the kept bytes in Base64;
an incident of 1.8 MB under a limit of 1 MiB is refused, still holds all its rows, and refuses new evidence). The response is
built in memory, so the memory of the process bounds it as well; nothing here measured that.

**Not covered.** Whoever holds the owner role of the control database can change the row of limits (within the ceilings),
and can disable a trigger; a compromised runtime role can not. The evidence limits and the bytes of the control log are
bounded; the rest of the control log (approvals, leases refused, watermark entries) is bounded by other means or not at all.
A pass or a run that is `FAILED` over the operation limit blocks the incident like any other failed run.

### Run tickets and abandoned tickets

A run takes a ticket before it reads anything, and the newest ticket of a scope is the only one whose run can be kept. A
ticket above the newest kept run of its scope is **outstanding**: a run that began and is not kept (running, crashed,
refused, or lost). It is superseded by the next ticket and never counts as resolved. The incident is not eligible, at the
freeze or at the reopening, until a run is kept under the newest ticket of every scope (`EVIDENCE_INCOMPLETE`, "a run is
still outstanding for scope X").

- **Who and when.** Only the Reconciliation credential may ask (any other credential, and an unknown one, is refused with
  401 or 403 before anything is read or written, so a stream of such requests changes nothing and holds no lock), and only
  while the incident reconciles or awaits authorization (`RECOVERY_PHASE_BLOCKED` otherwise). Every request is serialized
  under the lock of the head.
- **A ticket while the authorities are asked.** It returns the incident from `AWAITING_AUTHORIZATION` to `RECONCILING`, voids
  every pending approval of the incident (each with an `APPROVAL_VOIDED` entry, reason `RUN_TICKET_ISSUED`), and the old
  approvals can never reopen it: the same signed statements are refused afterwards (`TicketHardeningIT`).
- **What the log says.** The `RUN_TICKET` entry carries the incident, epoch, scope, sequence, a reason (`NEW_RUN`,
  `SUPERSEDES_OUTSTANDING` or `SUPERSEDES_AWAITING`) and the sequence of the outstanding ticket that it supersedes.
- **Bounds.** At most 5 outstanding tickets of one scope and 100 tickets in all (settings and ceilings above). The
  application refuses a request beyond a bound with `RUN_TICKET_LIMIT` (409) and the database refuses it again in a trigger
  (`RT001`, `RT002`). A refusal issues nothing, makes nothing eligible and unfreezes nothing. It is entered in the control log
  (`RUN_TICKET_REFUSED`) the first time for a scope of an incident and then at most once in 15 minutes, and in
  `run_ticket_refusal`, so a stream of refused requests cannot grow the log.
- **If a run crashed.** The incident stays ineligible, which is correct. Run reconciliation for the scope again: while the
  scope is under its bound, the run asks a new ticket, which supersedes the lost one, and the run that is kept under it ends
  the wait and resets the count of outstanding tickets. When the bound is reached, a new run is refused its ticket
  (`RUN_TICKET_LIMIT`, whose message names the newest ticket): Reconciliation records it as a `FAILED` run with the receipt
  `NO_TICKET` and states nothing, so the incident can not go on and **a new incident from the registered checkpoint is the
  way out**. The control plane would accept a statement under the newest ticket (a test states one directly), but no tool of
  this repository states a run under a ticket that it did not just take, so do not rely on that path. Nothing skips an
  outstanding ticket and nothing marks one resolved.
- **Not covered.** An approval is not re-checked against the tickets when it is submitted (only the freeze and the reopening
  are); the Reconciliation credential can still make an incident ineligible by holding its tickets outstanding up to the
  bound, which is a denial of recovery for that incident and authorizes nothing; whoever holds the owner role can insert
  tickets within the bound as well.

### Drill evidence

`FullRecoveryScenarioIT` (`tests/financial-e2e`) is one end-to-end drill on synthetic data. It runs the real control
plane and the real Wallet, Ledger, Transactions and Reconciliation services, with keys generated when the test runs, and it
takes about 70 to 90 seconds. It is evidence that the procedure above works in the sandbox, in this order and with these
refusals. It is not a rehearsal of production, it measures no RPO or RTO, and it proves nothing about real custody.

What the drill does, in order (the result of the last run of the commit that added it is in the implementation progress):

| Step | What happens | Real or stand-in |
|---|---|---|
| 1 | Deposits, a reservation (hold) and an unfinished deposit (journaled by the Ledger, credit not delivered to the Wallet until after the checkpoint) through the real money endpoints, and a funded wallet of a second tenant and book, so that two scopes have real rows in the Wallet, the Ledger and Transactions | Real services and endpoints. The protection guard (responsible gambling, know your customer) of Transactions is the synthetic guard of the module. The undelivered credit is a fault proxy between Transactions and the Wallet |
| 2 | One coordinated backup of the four databases (the only checkpoint of the drill, and it holds the unfinished deposit), owners before Transactions, facts read from scratch copies, canonical `ebenyra-backup/3` manifest that also states the two real scopes of the drill (`expectedScopes`) | Java port of `backup-coordinated.sh` (`DrillBackup`), because the scripts call `docker compose exec`. The table fingerprint uses the queries of the script but is not byte identical to it. The scripts themselves are run only by `scripts/check-images.sh` |
| 3 | Registration by `backup-registrar`; independent verification (restores the dumps into scratch databases of its own, recomputes the report) and attestation by `backup-verifier`; sequence given by the control plane. Refused: a manifest that is not canonical (`MALFORMED_MANIFEST`), the registrar attesting (403), an attestation of another report (`VERIFICATION_MISMATCH`), a manifest that names another dump (kept pending by the control plane, which reads no dump; the independent restore refuses it before attesting), a scope list that disagrees with its own digest or counts (`MALFORMED_MANIFEST`), and two scope lists that are consistent in themselves (one scope removed, one invented) which the control plane keeps pending and the independent verifier refuses because the scopes it recomputes from its restored copies differ. The manifest is `ebenyra-backup/3` and states exactly the two real scopes | Registration and attestation are the real control plane. The verifier is the Java port of `verify-backup.sh` and is not independent of the backup job in code, only in procedure |
| 4 | Incident opened by the operator. Refused: no credential, the Reconciliation, backup-registrar and approval-submitter credentials | Real control plane |
| 5 | Every service answers fenced: Transactions and Wallet `503 RECOVERY_IN_PROGRESS`, a Wallet hold and a Ledger reversal `503`; a recovery run before the incident reconciles is recorded as `FAILED` with receipt `NO_TICKET` | Real |
| 6 | Restore declaration with a checkpoint, the restored service and only one declared scope: the manifest states both, so the incident view shows both as `expectedScopes` with the basis `MANIFEST`, and the coverage is `DECLARED_ONLY` because the Wallet and the Ledger survive the restore (a second declaration is refused; advancing before the second scope is run is `SCOPE_NOT_EXAMINED`; the signed document carries `expected-scopes=` and `coverage=`); Transactions is dropped and restored from the dump of that one checkpoint, so that the deposit is pending again and a later deposit is forgotten | Real declaration. The restore is the drop-and-restore helper of the module, not `restore-coordinated.sh` |
| 7 | Reassertion over all scopes. Refused: no credential (401), the cashier credential (403), another incident (`INCIDENT_MISMATCH`). Failure injection: the owner does not answer the credits, the first pass ends `retrying`, Transactions restarts, the next call resumes and settles, a third call settles again. **The pending deposit is resolved from what the owners hold (read only) while the kernel is fenced, already in the first pass: it is `SUCCEEDED` with one `restore_operation` row of class `CONFIRMED`, one terminal event, no escalation, intake still answers 503 and no operation was created** | Real services; the fault is a proxy |
| 8 | A ticket for each declared scope, a recovery run of each, a concurrent second run of a scope refused (`RECOVERY_RUN_IN_PROGRESS`, held with a fault proxy while the first reads the Wallet), a statement under an earlier ticket refused (`RUN_SUPERSEDED`) | Real. The statement under the earlier ticket is built by the test with the Reconciliation credential |
| 9 | The run of the scope with money is `DISCREPANCIES` (nothing in flight: the unfinished deposit was resolved); the Wallet and the Ledger both state `UNKNOWN_OPERATION` for the forgotten deposit, each with a quarantine proposal | Real |
| 10 | Quarantine exactly as proposed, kept by the control plane, applied by Transactions and stated applied. Refused: a different intent fingerprint (`QUARANTINE_MISMATCH` at the control plane, `QUARANTINE_NOT_KEPT` at Transactions), another scope (`QUARANTINE_MISMATCH`; Transactions refuses a command for another scope), the incident frozen early (`EVIDENCE_INCOMPLETE`) | Real |
| 11 | **Lift of a quarantine: attempted for real and refused in the first incident.** The quarantined operation (a deposit that Transactions forgot) cannot complete in this incident: intake is closed, so the original finding persists and the newest run of the scope stays `DISCREPANCIES`. The real control plane therefore refuses the request of a lift with `LIFT_BASIS_NOT_PASSED` (409), Transactions holds no lift and the quarantine stays `ACTIVE`. The lift that succeeds is step 15 | Real refusal |
| 12 | The incident is frozen; evidence changes after the freeze and the incident is frozen again; approvals are signed by the two distinct authority keys and submitted. Refused: a reopening with no approval or with one, an approval over the earlier evidence digest (403 `RECOVERY_AUTHORIZATION_INVALID`), the technical key signing as the financial authority (403, same code), a replay (`APPROVAL_REPLAYED`), a second technical approval (`APPROVAL_ALREADY_PENDING`), a credential that may not submit or reopen (403). Money answers 503 until the second approval and the reopening; then it works | The control plane and the services verify with production code. The authorities and roots are the bootstrap program with file keys that it generates: no signing tool, no custody. The change of evidence after the freeze is a new run ticket of the empty scope (which unfreezes the incident at once and is refused a freeze until its run is kept) and the run statement under it, stated by the test with the Reconciliation credential |
| 13 | A routine reconciliation run after the reopening | Real |
| 14 | Ledger position equals available plus held for every wallet; every deposit, the one that was unfinished included, has one journal, one movement and one terminal outcome; no balance was changed by recovery; the hold is still active; no balance changed by the quarantine or the reopening; total money is the sum of the deposits | Real reads of the owners' databases and endpoints |
| 15 | **The lift that succeeds (ADR-021), in a later incident that restores nothing.** After the reopening the client retries the forgotten deposit with its recorded intent and the operation completes (a credit is not refused to a frozen wallet). A second incident declares nothing restored, reassert and reconcile; a recovery run of each scope in the manifest passes. The operator requests the lift, the two authority keys approve it, the control plane authorizes it, Transactions verifies the proof against its own roots and records it, and the quarantine reads `LIFTED`. The quarantine row, the balances, the hold, the freeze of wallet A and the counts of operations and reservations are unchanged, and the key still refuses another payload (`IDEMPOTENCY_CONFLICT`). The control plane kept that the lift was applied, so the second incident is frozen, approved and reopened | Real, with the production code of the control plane and the services. The authorities are the bootstrap program with file keys: not people, not custody |

What really happened, including what was not the expected result:

- **A checkpoint that holds unfinished work is recovered (the finding of ADR-024, resolved at development level).** The only
  incident of the drill declares the checkpoint taken while the deposit was unfinished. Transactions is restored with that
  deposit pending; the Wallet and the Ledger hold its effects. Before ADR-024 the reassertion settled but the recovery run
  was `INCONCLUSIVE`, its findings could not be quarantined, the incident could not be frozen and the drill had to declare
  a second incident against a later checkpoint. That workaround was deleted. Now the reassertion reads what the owners hold
  (read only) and finishes the operation as `SUCCEEDED` while the incident is open and the kernel fenced; the run is
  `DISCREPANCIES` (nothing in flight, one discrepant wallet), its quarantine is kept, and the incident is frozen, approved
  and reopened. The drill does not exercise an operation that stays escalated: see the matrix in
  [ADR-024, Slice H1-D as built](../adr/ADR-024-unfinished-operation-recovery.md#slice-h1-d-as-built), which names the
  test for each case, and Known limits, `Unfinished`.
- After the quarantine and the reopening, the routine run is `PASSED` for three wallets with no discrepancy. The wallet that
  the recovery run froze stays frozen (a new stake is refused `WALLET_BLOCKED`): only the governed release of the Wallet
  unfreezes it, and the drill does not use it. A deposit to a frozen wallet is accepted by design (a freeze stops stakes),
  which is why the drill checks a stake and not a deposit.
- `GET /v1/reconciliation/discrepancies` lists findings of every run of the scope, older runs included, so an operator
  must pick the findings of the newest run (the drill filters by run identifier).
- The binding of an incident is available only once its evidence is frozen (`EVIDENCE_INCOMPLETE` before). An approval
  over an evidence digest can therefore only be shown stale by changing evidence after the freeze.

Not covered by the drill, and not claimed: a restore of the Wallet or the Ledger (other tests restore them, without this
sequence), `restore-coordinated.sh` and the other scripts, a quarantine that is kept and not yet stated applied when a service
dies, a restore of the control plane database (ADR-023), real custody and a signing tool, the refusals around a lift (those are in `QuarantineLiftEndToEndIT`, `QuarantineLiftIT` and `QuarantineLiftDatabaseIT`), a lift of a quarantine that a later restore of Transactions removed (the carry-forward gap), a second
authority in a different person's hands, load, and any timing. The earlier form of the drill passed three times in a row on the machine that
built it (87 seconds each). The form with one incident passed alone once (72 seconds) and once inside the full gate; that is
not a statement about flakiness elsewhere.

### Scope coverage (N3)

Which scopes (`tenant.book`) must a recovery run cover? The control plane has no registry of them. It knows only what the
declared checkpoint, the newest third manifest and the operator say. Read the incident view before authorizing:

| `scopeCoverage` | Means | Does not mean |
|---|---|---|
| `VERIFIED_FROM_MANIFEST` | The declared checkpoint is an `ebenyra-backup/3` manifest, and Ledger, Wallet and Transactions are all restored from it. Every scope that the set held has a counting newest run | That no other scope exists |
| `DECLARED_ONLY` | The operator listed scopes and nothing stronger holds: a second manifest, a floor, or a scope-stating service survived the restore. Expected scopes of a manifest, if any (`scopeBasis`), are still required | That the list is complete |
| `UNKNOWN_LEGACY` | No manifest states which scopes exist. A scope that nobody ran is not seen | Anything about the scopes |

`scopeBasis` is `MANIFEST` (the declared checkpoint states them), `FLOOR` (it does not, but a newer third manifest does: its
scopes are the least that must be covered, and so for checkpoint zero) or `NONE`. `expectedScopes` lists them. The
evidence document carries `expected-scopes=` and `coverage=` lines only when the basis is `MANIFEST` or `FLOOR`.

The refusals: `SCOPE_NOT_EXAMINED` (a required scope has no newest run that counts, or its newest run is for another
checkpoint or epoch), `SCOPE_UNEXPECTED` (a ticket or run for a scope that nothing requires), `MALFORMED_MANIFEST` (a
third manifest whose scope list does not match its own digest or counts, or a manifest of one format that carries the
other format's fields). A forged scope list that is consistent in itself is not refused at registration, because the
control plane reads no dump: it is refused by `verify-backup.sh`, so **do not authorize a restore of a checkpoint whose
verification was not done by the procedure above**.

What an operator must still do: when a service survives the restore, list the scopes that it holds and the manifest does
not (the operator's own judgment; nothing derives them), and treat any scope created after the checkpoint as outside this
control. If a scope appears after the declaration, a run for it is refused and a new incident is needed. Provisional limits:
200 scopes per manifest and per declaration, not approved values.

### Governed lift of a quarantine

ADR-021, approved by the owner on 2026-12-09, development level. A lift closes a quarantine whose operation later
completed by its own recorded intent. It is an append-only record in Transactions (`quarantine_lift`): the quarantine is
never deleted or changed, and the guard that refuses a competing decision does not read the lift. A lift moves no
balance, creates no operation, releases no hold, settles no reservation and unfreezes no wallet.

When it applies: an earlier incident quarantined a finding; the client then retried the same intent after a reopening, so
that the operation completed with exactly the recorded intent; a later incident reconciles and a recovery run of the
scope that passed is the newest run of that scope. Only then:

1. `POST /v1/recovery-control/incidents/{id}/lifts/{findingId}` (`recovery-control:operate`). The control plane builds
   the request from the evidence that it kept and refuses with `QUARANTINE_NOT_KEPT`, `QUARANTINE_NOT_APPLIED`,
   `LIFT_BASIS_STALE` (no run that counts, a run outstanding, another checkpoint or epoch, a run older than the
   quarantine) or `LIFT_BASIS_NOT_PASSED`. `RECOVERY_PHASE_BLOCKED` outside `RECONCILING`.
2. Each authority reads `GET .../binding`, checks the request against the evidence it can fetch from the incident
   binding, signs `ebenyra-recovery-lift-approval/1` outside the system and the approval submitter sends it to
   `POST .../approvals`. A new run replaces the basis: the approvals of the old request count for nothing
   (`LIFT_REQUEST_STALE`) and a new request is built.
3. `POST .../authorize` returns the proof (trust document, both approvals, the authorization signed with the state key).
4. `POST /v1/money/restore/incidents/{id}/quarantines/{findingId}/lift` on Transactions with the proof, the tenant and
   the book, with `money:restore:lift`, which no shipped credential holds. Transactions verifies the proof against its own
   roots, minimum trust version and state key and records the lift under the mode `LIFT`. `GET
   /v1/money/restore/quarantines/{findingId}?tenantId=&bookId=` reports `ACTIVE` or `LIFTED` for a credential that covers that scope (404 for
   another scope, and for a quarantine whose scope cannot be established because its expected operation is not in the database).
5. Transactions states `ebenyra-recovery-lift-applied/1`. Until the control plane keeps it the incident cannot be frozen
   (`LIFT_NOT_APPLIED`). **If a step was interrupted, call the same step again**: nothing is recorded twice, and a lift that
   was recorded is judged when it was recorded.

A lift that is refused leaves everything as it was. Never edit `quarantine_lift` or the lift tables of the control plane: the
database refuses it, and the control log keeps `LIFT_REQUESTED`, `LIFT_APPROVAL_SUBMITTED`, `LIFT_AUTHORIZED` and `LIFT_APPLIED`.

### Scheduled routine reconciliation

[ADR-025](../adr/ADR-025-scheduled-routine-reconciliation.md), development level, **off by default**. A schedule runs the
ordinary reconciliation (the call of `POST /v1/reconciliation/runs`) of each scope that the deployment lists, as its own
principal, one sweep at a time across instances.

- **Turn it on** with `EBENYRA_RECONCILIATION_SCHEDULE_ENABLED=true` and the scopes
  (`ebenyra.reconciliation.schedule.scopes[n].tenant-id` and `.book-id`, at most 200). With no scope the service does not
  start: nothing discovers scopes and nothing is assumed. The interval, the limit of a scope (5 minutes), the attempts (3),
  the backoff and the lease are technical values, not approved thresholds.
- **What it never does.** It asks for no run ticket, states no evidence to the control plane, reads nothing that only a
  recovery run reads, and quarantines, lifts, reopens, reasserts, restores or compensates nothing. An architecture rule
  enforces that the schedule's packages depend on nothing of recovery. It holds one permission, `reconciliation:run:routine`.
- **When it runs.** Only while the service holds an open (or legacy) lease. If the fence closes in the middle, the sweep
  records that scope `FENCED` and stops; it forces nothing, and writes of a run are admitted by the fence and the database as
  for anyone.
- **What it keeps.** `reconciliation_sweep` (one row per sweep: `RUNNING`, `COMPLETE`, `PARTIAL`, `INTERRUPTED`, `ABANDONED`) and
  `reconciliation_sweep_scope` (one append-only row per scope: its outcome and the run that it names). **`COMPLETE` means that
  every listed scope has a run, whatever the run found**: the discrepancy alert is the signal for findings.
- **One at a time.** A unique index admits one `RUNNING` sweep; a lease (25 minutes by default) that the holder renews before each attempt, with the clock of
  the database, and a fencing sequence that every write names. An instance that loses its lease writes nothing more. An
  expired sweep is marked `ABANDONED` by the next instance or at startup.
- **Stopping.** The scope in progress finishes (15 seconds by default) and the sweep ends `INTERRUPTED`.
- **If a sweep is stuck `RUNNING`.** Wait for its lease (25 minutes by default) or start an instance, which abandons it. Do not
  edit the table: the database refuses it.
- **Metrics and alerts.** `ebenyra_reconciliation_sweeps_total{status}`, `..._sweep_scopes_total{outcome}`,
  `..._sweep_skipped_total{reason}`, `..._sweep_uncovered_scopes`, `..._sweep_last_complete_timestamp_seconds`,
  `..._sweep_enabled`. Alerts `ReconciliationSweepStale` (on, and no sweep covered every scope for two hours) and
  `ReconciliationScopeFailed` (an error or a timeout).
- **Not claimed.** That a routine run detects an undeclared restore, that scopes that are not listed agree, or any behaviour
  under load. A cancelled run is interrupted and ends `FAILED` by itself; a run that a crash leaves `RUNNING` stays so.

### Anchor of control head commitments

[ADR-023](../adr/ADR-023-watermark-trust-anchor.md), development level, **off by default**. The control plane commits the position
of its own hash-chained control log to an anchor, signed with an anchor key that is not the state key.

> **The only adapter is a sandbox file. It is not an independent failure domain and not write-once. It proves the behaviour of
> the control plane toward an anchor, not the independence of one.** Where no independent anchor is deployed, a restore of the
> control plane database and a rollback of the whole stack are **not detected**, and nothing may be said otherwise.

- **Configure** `EBENYRA_RECOVERY_ANCHOR_ENABLED=true`, `..._SANDBOX_ACKNOWLEDGED=true` (it states that the adapter is a sandbox stand-in), `..._SANDBOX_FILE`, `..._PUBLIC_KEY` and `..._SIGNING_KEY_FILE` (a PKCS#8
  Ed25519 key that is not the state key). With any of them missing the control plane does not start.
- **What it does.** An opening (`OPEN`) lease is not signed until its log position is anchored. Other leases are given
  without waiting. Every few seconds, and at startup, the newest commitment is compared with the local log.
- **When it detects.** `ROLLBACK_DETECTED`: the anchor holds a position beyond the end of the local log. `FORK_DETECTED`: the local
  entry at the committed position has another digest. `ANCHOR_REGRESSION`: the anchor holds less than was seen, or its chain does
  not verify. All three are **sticky**: every lease of every phase is refused (`RECOVERY_ANCHOR_ROLLBACK_DETECTED`, 503, not
  retryable), the services fence when their leases run out, and nothing in the process clears it. Metric
  `ebenyra_recovery_anchor_rollback_detected` is 1 and the alert `ControlPlaneRollbackDetected` (critical) fires.
- **What to do on a detection.** Do not restart to make it go away: it would be found again. Treat the control plane as
  untrustworthy. Establish which state is right: the control database, or the anchor. Never edit the anchor file to match a
  restored database. The governed re-anchor after a legitimate restore (`ebenyra-recovery-reanchor/1`, two of two, then an epoch
  above the anchor's) is **designed and not built**, so a person with the owner's approval must decide.
- **Outage.** An anchor that cannot be read is not a rollback. Verification keeps its last good result for the grace period (60
  seconds); after it, opening leases are refused (`RECOVERY_ANCHOR_UNAVAILABLE`, retryable) and the other leases continue. Alerts
  `AnchorUnavailable` and `AnchorStale`.
- **A crash between the local commit and the append** leaves the anchor behind the log. That is not a rollback: the position is
  anchored at the next lease.
- **Not built.** The anchor sequence in the lease and a service that refuses a lower one; the governed re-anchor; refusal of every
  state change while the anchor is down (only lease signing is guarded); a production anchor and its credentials; a drill with people.

### Known limits

| Id | Limit | Severity |
|---|---|---|
| N3 | **Open. Option 2 of ADR-022 is built at development level; N3 remains a production blocker** wherever complete coverage cannot be established, which is every restore that leaves a scope-stating service running and every deployment, because no authoritative scope source exists. **Closed:** an `ebenyra-backup/3` manifest states the scopes that its set held, derived from the restored copies of the Wallet, Ledger and Transactions dumps, recomputed by the verifier; a restore of such a checkpoint requires a counting newest run for each of them, and a declared list can only add. A second manifest is never read as one that states no scope. Checkpoint zero has the floor of the newest third manifest. **Not closed:** scopes created after the checkpoint, scopes that a surviving (not restored) service holds and the manifest does not state, a scope whose table is not in `scopes.sql`, any live inventory of the services (not built; `SCOPE_INVENTORY_MISSING` does not exist), and any restore with a second manifest and no third one (`UNKNOWN_LEGACY`). See [Scope coverage](#scope-coverage-n3) | High as a production blocker (an authorization can be given while a scope that nobody ran exists). Medium for the sandbox, where the authorities are told to judge it |
| N4 | **Resolved**, as shown by the tests of the implementation progress (S-N4). A submission parses only its own statement and reads what is kept from summary columns; an incident holds at most a number of runs per scope, of bytes and of findings, refused as `EVIDENCE_LIMIT` and counted again by the database. The values are technical limits that need an owner decision. Residual: the summary columns are checked against each other and not against the statements, so the binding that an authority is shown is built from the statements and refused when it does not give the frozen digest; the control log keeps a copy of every kept statement, which is bounded one to one by the same byte limit and is not counted in it (see [Evidence limits](#evidence-limits)); run tickets are bounded (see Tickets L9 below) | Low |
| N5 | The versions `/1` of the earlier statements changed their field sets without a bump. Quarantine is `/2` since the scope was added and `/1` is no longer read | Low (sandbox only, no data to migrate) |
| Runs | A recovery run that a crash left `RUNNING` blocks the next recovery run of its incident and scope (fail closed) until an operator ends it in the Reconciliation database; nothing ends it by itself, and migration V10 of Reconciliation fails while two such runs exist. The summary columns of a run in the control database are checked against each other, not against the statement body: a runtime role that wrote both could make them disagree, and the control plane parses the body again on every read | Low |
| Unfinished | **Resolved at development level for what the tests prove (ADR-024, slices H1-A to H1-D built): the original checkpoint that holds an unfinished operation is recovered by the drill; what is escalated stays escalated and blocks the incident.** Transactions resolves, in each reassertion pass and while the kernel stays fenced, an operation that was unfinished at the checkpoint when its owners confirm it: the Wallet's receipt or the Ledger's journal for the original command key is read (read only), the confirmed steps are recorded and the operation finishes `SUCCEEDED`, or is rejected under the existing rule in the one narrow case (D2). What is **not** resolved: an operation whose owner holds no receipt (an owner restored behind, an effect never delivered, a decision step that was never taken), whose identity conflicts, whose refusal came after an effect, that is legacy, quarantined or recovery-blocked, or that competes with another decision. Those are recorded and escalated, and recovery never sends them, so they stay `PENDING` while the incident is open. The control plane now requires evidence that the last pass examined every operation (`pass/2`, `operation/1`) and that the newest run of each scope read exactly the pending operations that the pass left (`run/3`), and it never lets a review clear the escalation of an unfinished operation (D5): such an incident cannot be frozen for authorization, and only a new incident from another checkpoint, or a later pass that finishes the operation, leads out of it. A `pass/1` or a `run/2` never counts for an incident with a declared restore. The drill `FullRecoveryScenarioIT` recovers the original checkpoint with one incident (the second incident against a later checkpoint was deleted); the real control plane judges a resolved deposit and an escalated finalization in `RealUnfinishedOperationIT`, with a restore that declares nothing restored, and refuses to reopen an incident whose escalated operation an operator reviewed. The matrix of cases (pending deposit, reserve and payout, reservation, settlement, cancellation, lost Wallet and Ledger acknowledgments, partial operations, competing decisions, two SIGKILLs of Transactions in the middle of a pass, repeated restores and reassertions, operations that cannot be resolved) is in [ADR-024, Slice H1-D as built](../adr/ADR-024-unfinished-operation-recovery.md#slice-h1-d-as-built), test by test, with what is not covered. Outbox events of operations finished in recovery follow D3: one terminal event each, and a consumer must deduplicate by `(aggregate_id, event_type, aggregate_version)` because the event identifier is random | High for an incident that needs a checkpoint with unresolved operations (it cannot be authorized). D1 to D5 stay open for the owner and the conservative defaults are in force |
| Schedule | The scheduled routine reconciliation (ADR-025) covers exactly the scopes that the deployment lists: there is no scope inventory, so a scope that is not listed is not examined and no sweep says otherwise. `COMPLETE` means each listed scope has a run, not that the scopes agree. A routine run does not detect an undeclared restore. A cancelled run ends `FAILED` by itself; a run that a crash leaves `RUNNING` stays so | Medium for a draft pull request. High before real funds if the list of scopes is incomplete |
| Anchor | The anchor of ADR-023 has only a sandbox adapter, which is not an independent failure domain and not write-once. Off by default; then a restore of the control plane database and a rollback of the whole stack are not detected. The anchor sequence is not in the lease, the governed re-anchor is not built, and only lease signing is guarded while the anchor is down | High release blocker before any real funds |
| Lift | A governed lift exists at development level (ADR-021, below). **Known limits:** a quarantine or a lift that a later restore of the Transactions database does not bring back is lost with it, and nothing re-applies it (carry-forward gap); a lift needs a run of the scope that passed, so an unrelated finding in the scope blocks it until it is resolved; each finding of one subject is lifted separately; a `REVERSED` reservation and a `LEGACY` quarantine are never lifted; no custody of the authority keys; no metric or alert yet | Medium for a draft pull request. A High release blocker before any real funds until the owner accepts the limits |
| Locks | The session advisory lock that serializes the reassertions of one incident is taken in one Transactions database on one connection, with a key that folds the incident identifier into 64 bits. It serializes nothing across databases or after a failover, a lost connection releases it while the work goes on, and two incidents may share a key (they then wait for each other) | Low |
| Outage | A 5xx answer of the control plane is reported as retryable and not as a refusal by the quarantine command. Only status 200 with a receipt of the same statement means that it was kept; any other answer is not kept (`UNEXPECTED_<status>`, `UNEXPECTED_RECEIPT`). A reassertion statement that was not kept is only counted (`evidenceKept` false) | Low |
| Outstanding | A run ticket above the newest kept run of its scope (a run begun and not kept: still running, crashed, refused, or refused over a limit whose breach record failed to write) makes the incident ineligible at the freeze and again at the reopening (`EVIDENCE_INCOMPLETE`, "a run is still outstanding for scope X"). A ticket issued while the evidence is frozen unfreezes it and voids the pending approvals, as new evidence does. Not covered: a non-run item refused over a limit whose breach record fails to write leaves no ticket to show it, and an approval is not re-checked against the tickets (only the freeze and the reopening are) | Medium |
| Regression clearing (M3) | **Decided by the owner, built as far as the tests prove.** A recorded watermark regression is sticky within its epoch until a subsequent governed recovery epoch, whose row starts clean. The trigger of the table refuses clearing, lowering or rewriting for the runtime role and for the owner role (`WatermarkRegressionIT.noRoleAndNoCodePathCanLowerOrClear...`: updates and upserts of both roles, delete and truncate); the port that the application uses has no operation that clears, and no HTTP route reaches the table (all routes are GET or POST and none names a watermark or a regression). There is no clear endpoint and none is to be built. A governed clearing within an epoch is not built. Not covered: whoever disables the trigger as owner, and a restore of the control database | Low for a draft pull request |
| DB limits (L6) | **Mitigated as far as the tests prove.** The database reads the limits from the table `recovery_limits`, which the runtime role can only read, written by the owner role when the migrations run from the validated configuration; configuration that is not positive or is above a hard ceiling stops the start, and the table refuses it again; a test compares the application's limits with the table after each start. Not covered: the owner role can change the row within the ceilings, and the control log of the change is not written (the row has a time of the last update) | Low |
| Regression blind spots (L8) | A regression is not seen when the counter that a service reports is 0, and the client latch of a service uses its local gate epoch rather than the epoch of the control plane | Medium |
| Tickets (L9) | **Mitigated as far as the tests prove.** A scope of an incident takes at most 5 outstanding tickets and 100 in all by default (ceilings 20 and 500), checked by the application (`RUN_TICKET_LIMIT`, 409) and by a trigger; a refusal is entered in the control log at most once in 15 minutes for a scope. Only the Reconciliation credential may issue one and every request is serialized under the lock of the head. The holder of that credential can still hold an incident ineligible by leaving tickets outstanding up to the bound, and at the bound only a new incident leads on (see [Run tickets](#run-tickets-and-abandoned-tickets)) | Low (denial of recovery for one incident only, nothing is authorized) |
| Unfinished checkpoint (H1, ADR-024) | The tracing is in the ADR (`ReassertionService` replayed only recorded steps, `settled` ignored operations, `EvidenceSet.lastPass` states no operation count). Slice H1-B fixes the Transactions side as described in `Unfinished` above; slice H1-C builds the control plane side (`pass/2`, `operation/1`, the review rule of D5, Reconciliation `run/3`); slice H1-D recovers the original checkpoint in the drill and adds the matrix tests. Open: a drill that combines a real restore, the real control plane and an operation that stays escalated (the tests that exist cover each part separately), a kill during the resolving transaction itself, a second restore after reassertion began, the owner decisions D1 to D5, and what the control plane cannot check (the class of an operation comes from Transactions alone) | High design finding, resolved at development level for what the tests prove (slice H1-D); not a production claim |

## Assumptions

- Services and databases of one deployment share an environment and a deployment name.
- Clocks run at comparable rates. The fence's quiet time assumes that no database transaction outlasts the configured
  timeout. The runtime roles of the services carry it (5 seconds, set when the databases are provisioned) and the control
  plane refuses a configured value below it. A compromised runtime role can reset it.
- RPO and RTO are not assumed, measured or promised. The drill proves that the scripts work on synthetic data in one
  sandbox.
