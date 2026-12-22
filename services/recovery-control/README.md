# Recovery control plane (outside the catalog)

**Partially implemented, synthetic only** ([ADR-020](../../docs/adr/ADR-020-recovery-control-plane.md)) | Platform recovery | P0

Source: [ADR-019](../../docs/adr/ADR-019-recovery-architecture.md) and [ADR-020](../../docs/adr/ADR-020-recovery-control-plane.md). It has no S number and no domain card, because it is not a business capability. See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own recovery epochs, checkpoint registration, the authority trust registry, recovery approvals and the control log. It owns no balance, journal, wager or player data and moves no money.

## Architecture profile
**Moderate DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: state machine, append-only audit log. Other implementation choices require an approved specification and ADR.

## Code layout
Profile-native: one module (`services/recovery-control`) with the package layout of the
[hexagonal standard](../../docs/engineering/hexagonal-architecture.md). It is not a Rich service, so the
[modular standard](../../docs/engineering/modular-service-architecture.md) does not apply. Its POM declares the
platform, the transaction boundary and the three common modules; it wires no outbox and no fence (the fence module is
a test dependency).

## Owned conceptual model
ControlHead; TrustDocument; AuthorityKey; BackupCheckpoint; RecoveryIncident; IncidentEvidence; Approval; KeyRevocation; ServiceWatermark.

Private logical DB: `db_recovery_control`, in a PostgreSQL cluster separate from the financial databases. Own credentials (`control_owner`, `control_app`), migrations, backup, restore and retention; no foreign service SQL. Never restored together with a financial database.

## Semantic contracts
Commands/queries: RegisterTrustDocument (implemented); RegisterCheckpoint and VerifyCheckpoint (implemented); InitiateIncident, DeclareRestore, AdvancePhase, SubmitEvidence, ReadBinding, ReadLease, SubmitApproval, Reopen and RevokeKey (implemented).

Published events: none. The control log is the record.

Collaborators: wallet, ledger, transactions and reconciliation request a lease from it every few seconds, report their gate, and (Transactions and Reconciliation) state recovery evidence to it. Each is fenced by what it answers.

## Invariants and recovery
The log is append-only and chained by the database; the control head never decreases and each change names a log entry of its transaction; the checkpoint sequence advances only with a registered set and never the epoch; approvals are never rewritten; a trust document needs both roots; one principal string, subject string or key cannot stand for both authorities. The subject is compared after NFC and lower casing. The system cannot prove that two different people hold the two keys: personal separation rests on the two root holders, who sign the trust document, and on the custody of the keys. No authority key may be a root key. An epoch's watermark floor belongs to that epoch and is raised only by an open gate of it.

When it cannot decide, it refuses.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the approved design, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
- Nothing beyond the sandbox before key custody and the authorities are decided.

## Implemented slice

`POST /v1/recovery-control/trust-documents` with the permission `recovery-control:trust`. The body
holds `document`, `technicalRootKey`, `technicalSignature`, `financialRootKey` and
`financialSignature`, all Base64. It answers `version`, `digest` and `logSequence`, and repeating
the current document answers the same.

Refusals: `INVALID_PUBLIC_KEY`, `MALFORMED_STATEMENT` and `INVALID_TRUST_DOCUMENT` (400),
`RECOVERY_AUTHORIZATION_INVALID` (403), `TRUST_VERSION_CONFLICT` (409),
`CONTROL_PLANE_MISCONFIGURED` (503). A refused trust document writes nothing and is not yet
audited in the control log.

`POST /v1/recovery-control/checkpoints/registrations` (`recovery-control:backup-register`) takes
`manifest`, the Base64 of a canonical `ebenyra-backup/2` or `ebenyra-backup/3` document (the third states the scopes of the set, `expectedScopes`; a second one states none and its scopes are unknown, never empty). `POST
.../registrations/{manifestDigest}/verification` (`recovery-control:backup-verify`) takes
`verificationReportDigest` and `outcome` (`VERIFIED` or `FAILED`). Both answer `manifestDigest`,
`state` and `checkpointSequence`. Repeating either changes nothing
([ADR-020](../../docs/adr/ADR-020-recovery-control-plane.md#checkpoint-registration)).

Refusals: `MALFORMED_MANIFEST` and `CHECKPOINT_OUT_OF_SCOPE` (400), `SEPARATION_REQUIRED` (403),
`NOT_FOUND` (404), `TRUST_REQUIRED`, `CHECKPOINT_NOT_ELIGIBLE`, `CHECKPOINT_STALE`,
`CHECKPOINT_INCOMPATIBLE`, `CHECKPOINT_DECIDED` and `VERIFICATION_MISMATCH` (409).

| Endpoint under `/v1/recovery-control` | Permission |
|---|---|
| `GET /state`, `GET /incidents/{id}/binding` | `recovery-control:read` |
| `POST /incidents` with `incidentId` and `reason` | `recovery-control:initiate` |
| `POST /incidents/{id}/restore-declaration` with `checkpointSequence`, `restoredServices` and optionally `scopes` (the operator's own list of `tenant.book` scopes, which can only add to the `expectedScopes` of the declared checkpoint's manifest; it does not close N3, see ADR-022); `POST /incidents/{id}/phase` with `phase` | `recovery-control:operate` |
| `POST /incidents/{id}/evidence` with `statement`, Base64 | `recovery-control:evidence` as `reconciliation` or `transactions`; `recovery-control:operate` for a review |
| `POST /incidents/{id}/runs` with `tenantId` and `bookId`: a ticket for a run of that scope, answered `{incidentId, scope, runSequence}`; only while the incident reconciles or awaits | `recovery-control:evidence` as `reconciliation` |
| `POST /leases` with `service`, `challenge`, `gateEpoch`, `gatePhase` and `watermark` | `recovery-control:lease`, by the credential named like the service. A `watermark` below the floor of the same epoch is answered `409 RECOVERY_WATERMARK_REGRESSION` (kept, logged, counted; see [the runbook](../../docs/operations/disaster-recovery.md#watermark-regression)) |
| `POST /incidents/{id}/approvals` with `statement` and `signature`, Base64 | `recovery-control:approval-submit` |
| `POST /incidents/{id}/lifts/{findingId}`: the request of a governed lift of a quarantine (ADR-021), built from kept evidence; only while the incident reconciles. `GET .../binding`, `POST .../approvals` with `statement` and `signature`, and `POST .../authorize` complete it | `recovery-control:operate` (request, authorize), `recovery-control:read` (binding), `recovery-control:approval-submit` (approvals). The statement that Transactions applied the lift is sent to the evidence endpoint by `transactions` |
| `POST /incidents/{id}/reopen` | `recovery-control:operate` |
| `POST /revocations` with `statement` and `signature`, Base64 | `recovery-control:revoke` |

Further refusals: `INVALID_EVIDENCE` and `INVALID_DECLARATION` (400), `INCIDENT_SUPERSEDED`,
`IDEMPOTENCY_CONFLICT`, `RECOVERY_PHASE_BLOCKED`, `CHECKPOINT_UNKNOWN`, `EVIDENCE_INCOMPLETE` and
`EVIDENCE_CONFLICT` (409), `RECOVERY_FENCE_UNAVAILABLE` (503). For approvals and revocations also
`INVALID_REVOCATION` (400), `RECOVERY_AUTHORIZATION_INVALID`, `KEY_REVOKED` and `APPROVAL_EXPIRED`
(403), and `APPROVAL_REPLAYED` and `APPROVAL_ALREADY_PENDING` (409). Their refusals are entered in
the control log ([ADR-020](../../docs/adr/ADR-020-recovery-control-plane.md#approvals-revocation-and-reopening)).

| Setting | Meaning |
|---|---|
| `EBENYRA_RECOVERY_ENVIRONMENT` | Only `sandbox` starts |
| `EBENYRA_RECOVERY_DEPLOYMENT` | Name that every trust document must state |
| `EBENYRA_RECOVERY_TECHNICAL_ROOT_FINGERPRINTS`, `EBENYRA_RECOVERY_FINANCIAL_ROOT_FINGERPRINTS` | SHA-256 of each accepted 32 byte root key. Empty refuses every document |
| `EBENYRA_CALLER_TRUST_OPERATOR_SHA256` | Credential that may submit trust documents |
| `EBENYRA_CALLER_BACKUP_REGISTRAR_SHA256`, `EBENYRA_CALLER_BACKUP_VERIFIER_SHA256` | Credentials that register and verify backup sets |
| `EBENYRA_CALLER_RECOVERY_OPERATOR_SHA256` | Credential that initiates and operates incidents |
| `EBENYRA_CALLER_APPROVAL_SUBMITTER_SHA256`, `EBENYRA_CALLER_REVOCATION_SUBMITTER_SHA256` | Credentials that submit approvals and revocations. Only the signatures make them count |
| `EBENYRA_CALLER_RECOVERY_LEDGER_SHA256`, `..._WALLET_SHA256`, `..._TRANSACTIONS_SHA256`, `..._RECONCILIATION_SHA256` | One credential per financial service |
| `EBENYRA_RECOVERY_STATE_KEY_FILE` | Sandbox only: a PKCS#8 Ed25519 file created when the environment starts. Empty: no lease |
| `EBENYRA_RECOVERY_LEASE_TTL`, `EBENYRA_RECOVERY_TRANSACTION_TIMEOUT` | 10s and 5s by default, between 1s and 1m. The transaction timeout may not be below the 5s that the services enforce on their database roles and connections (`FenceTimeouts`): a smaller value is refused at start. Not approved service levels |
| `EBENYRA_RECOVERY_DEADLINE_WORKER_ENABLED` | On by default |

Known limits of the revocation and audit design: a revocation applies to one key version. A
`PERSONNEL` revocation of a person therefore also needs a new trust document that drops the other
key identifiers and versions of that principal; until then they stay valid. An unexpected failure
of an audited use case is recorded with the generic code `UNEXPECTED_FAILURE` and says nothing
about whether the work committed. The database refuses an opening without one consumed approval of
each role for its incident, and an epoch without its incident; a runtime role that writes consistent
rows of its own still satisfies both, so a service must verify the approvals itself.

A watermark regression is kept per service and epoch and is not cleared within the epoch. It starts no incident. Detecting a restore of this service's own database, or a rollback of the whole stack, needs the trust anchor of ADR-023, which is not built.

The lease also carries `reopened-at`, `reopened-log-seq` and `watermark-epoch`. Every service
verifies an opening with `common.recoverytrust.ReopeningVerifier` (`common/java/common-recovery-trust`)
([ADR-020](../../docs/adr/ADR-020-recovery-control-plane.md#what-a-service-verifies)).

Wallet, Ledger, Transactions and Reconciliation lease from this service and are fenced by it
([ADR-020](../../docs/adr/ADR-020-recovery-control-plane.md#the-fence-in-the-four-services)); a reopening opens their
gates only through the lease. In the integration tests of those services a stand-in answers instead of this one; the
image gate opens the sandbox through the real one. The state of this service changes only through its own use cases.
There is no signing tool: keys are held and used outside the system.

### Anchor of control head commitments (ADR-023)

Off by default. With it configured (`ebenyra.recovery-control.anchor.*`) the control plane commits the position of its control log
to an anchor, signed with an anchor key that is not the state key, before it signs an opening lease; it verifies the anchor at
startup and every few seconds, and a rollback, a fork or a shrinking anchor is sticky and stops every lease. **Only a sandbox file
adapter exists: not an independent failure domain, not write-once.** Without an independent anchor a restore of this service's
own database is not detected. The anchor sequence in the lease and the governed re-anchor are not built. See the
[runbook](../../docs/operations/disaster-recovery.md#anchor-of-control-head-commitments).
