# ADR-020 — External recovery control plane

- Status: accepted for implementation (owner approval of the external recovery control plane and
  two-of-two signing). **Only the skeleton and the trust registry exist**:
  [Implementation status](#implementation-status) governs what exists. Nothing is fenced yet.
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
  no S number, because it is not a business capability. It will own recovery epochs, checkpoint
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
  control plane. The configured epoch floor and verification of both approvals by every service stay,
  so the control plane alone cannot reopen. It will be able to keep the services fenced.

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

### Fail-closed limits of this skeleton

- It starts only with the environment `sandbox`. No production custody of keys is selected.
- With no configured root it refuses every document. The shipped sandbox configures none.

## Implementation status

| Part | State | Evidence |
|---|---|---|
| Module, image, private cluster, ArchUnit registration | Implemented | Local gates |
| Schema with append-only and monotonic guards | Implemented for the whole designed schema. Only the log, head, trust document, principal and key tables are written by code | `ControlDatabaseIT` |
| Trust registry | Implemented | `TrustDocumentTest`, `TrustRegistryIT` |
| Checkpoint registration | **Not implemented** | None |
| Incidents, state machine, signed lease, state key | **Not implemented**. The database guards the phase graph | None for the application |
| Approvals, revocation, reopening | **Not implemented** | None |
| Fence in the financial services | **Not implemented** | None |
| Scripts, drill, runbook, recovery metrics and alerts | **Not implemented** | None |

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
- A recovery incident row cannot yet be updated by the runtime role. The designed grants omit it,
  and the commit that declares a restore must add what it needs by a forward migration.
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
