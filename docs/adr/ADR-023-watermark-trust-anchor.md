# ADR-023 — Watermark regression and an independent trust anchor

- Status: **part 1 (same-epoch regression) is implemented under ADR-019 M5. Part 2, the independent anchor of control head
  commitments: its architecture was approved by the owner on 2026-12-08 (final closure mandate, section 4) and is
  implemented at development level on 2026-12-09, with a sandbox adapter that is not an independent anchor. No production
  storage, vendor, KMS or HSM is selected.** A restore of the control plane, and a rollback of the whole stack, remain
  **unsupported and undetected wherever no independent anchor is deployed**, and this ADR makes no claim of arbitrary
  rollback detection.
- Date: 2026-12-07 (proposed), 2026-12-09 (architecture approved, development implementation)
- Owner: Danny Sequeira
- Affects: S28 recovery control plane, ADR-019 M5, ADR-020, the runbook

## Terms

"Trust anchor" also names the roots that verify a trust document (`TrustAnchors`, ADR-020). This ADR is about something else:
an **independent anchor of control head commitments**, called `HeadAnchor` in the code, so that the two are never confused.

## Part 1 — what can be detected without new infrastructure

- **A database restored from an older epoch**: refused by admission and by the gate trigger (ADR-020).
- **A same-epoch restore of a service database**: visible when the watermark that the service reports is below the floor
  that the control plane signed for that epoch. The watermark advances on every lease request, so a restore is missed if the
  dump was taken within about one lease interval before the incident. The service fences itself, the control plane refuses
  its lease, keeps the regression for that service and epoch, enters `WATERMARK_REGRESSION` in its control log and exports a
  metric, and an alert fires. No incident is started automatically. **M3:** the regression is sticky within its epoch: no
  role and no code path lowers or clears it, there is no clear endpoint, and only a later governed recovery epoch is clean
  (`WatermarkRegressionIT`).

## Part 2 — what cannot be detected locally

A restore of the control plane's own database, and a restore of every database together with a configuration rollback,
leave no local evidence of an earlier state, because the memory that would show it was restored too. Detecting them needs
a durable memory outside the restored hosts.

## Decision (architecture approved; development implementation)

1. **The control plane commits the position of its control log to an anchor.** The control log is already a hash chain
   (`control_log`: sequence, previous digest, entry digest). A **commitment** (`ebenyra-recovery-anchor/1`) states the
   environment, the deployment, the anchor sequence, the log sequence and digest, the epoch, the phase, the trust version,
   the digest of the previous commitment and the time. It is signed with an **anchor key that is not the state key**: whoever
   can sign a lease must not also be able to write the memory that detects a rollback.
2. **The contract of `HeadAnchor`.** (a) A commitment is appended only as the next of the chain: its sequence is one more than
   the newest and its previous digest is the newest's, so two writers cannot both append number *n* and history cannot be
   rewritten; (b) the anchor verifies the signature of every commitment against its own configured public key and the whole
   chain on every read; (c) nothing is ever deleted, and log position and epoch never go back; (d) it lives in a failure
   domain that a restore of the control plane, of the financial databases or of their hosts does not reach, takes a
   credential of its own, and is not part of the restore procedure.
3. **When it commits.** Before an **`OPEN` lease** is signed, its log position is anchored; if the anchor cannot take it, the
   opening lease is refused (`RECOVERY_ANCHOR_UNAVAILABLE`, retryable) and the services, whose leases then run out, fence.
   A lease of any other phase is signed without waiting, because fencing is the safe direction; its position is anchored when
   the anchor can take it.
4. **Verification.** At startup and every few seconds, the newest commitment is compared with the local log. A commitment
   beyond the end of the local log is `ROLLBACK_DETECTED`: the database of this control plane is older than what it
   committed. A local entry whose digest differs from the committed digest at the committed position is `FORK_DETECTED`.
   An anchor that shrinks (it holds less than this process saw) or whose chain does not verify is `ANCHOR_REGRESSION`.
   **All three are sticky**: nothing in the process clears them, every lease of every phase is refused
   (`RECOVERY_ANCHOR_ROLLBACK_DETECTED`, not retryable), and the services fence when their lease runs out. The control plane
   does not stop its other endpoints; with no lease given, nothing it decides can open a service.
5. **A local log that is ahead of the anchor is not a rollback.** If the control plane committed locally and stopped before it
   could append, the next opening anchors the position. This is the case of a crash between the local commit and the append,
   and it needs no outbox because the commitment is derived from the head at the time of the lease.
6. **Outage.** An anchor that cannot be read is neither a pass nor a rollback. Verification keeps its last good result for a
   grace period (default 60 seconds); after it, opening leases are refused. Leases of other phases continue.
7. **No anchor configured** (the default): the control plane says so (`ebenyra_recovery_anchor_enabled` is 0), is inert in this
   respect, and a restore of its own database is not detected by anything.

## What a production anchor must be (requirements, not a selection)

A separate failure domain from the control database and the financial databases; write-once or append-only with retention
and no administrative rewrite; a credential that no financial service and no restore script holds; authentication of the
writer and integrity of each commitment (the signature above); durable acknowledgement before an opening is signed; and
outside the restore procedure. No vendor, storage, KMS or HSM is chosen by this ADR.

## What is built

- `HeadCommitment`, `AnchoredCommitment`, the port `HeadAnchor` with its contract, the port `AnchorSigner`, and
  `AnchorService` (verification, the guard before a lease is signed, sticky detection), wired into `LeaseService` through a
  guard so that no lease is signed past it.
- `SandboxFileHeadAnchor`: a hash-chained file on a volume, `SANDBOX: not an independent failure domain and not write-once`.
  It implements the contract and is tested against it (`SandboxFileHeadAnchorTest`), but anyone who can write the file can
  rewrite it, and a volume that a restore touches proves nothing against that restore. `FileKeyAnchorSigner` reads the anchor
  key from a sandbox file, like the state key. Neither may be called a production anchor.
- Turning it on needs `sandbox-acknowledged=true`; the enabled gauge carries the tag `adapter="sandbox"`; an anchor whose commitments name
  another environment or deployment is `FORK_DETECTED`.
- Metrics `ebenyra_recovery_anchor_enabled`, `..._rollback_detected`, `..._last_verified_timestamp_seconds`, `..._sequence`,
  `..._verifications_total{state}`, `..._failures_total{kind}`, and alerts `ControlPlaneRollbackDetected` (critical),
  `AnchorUnavailable` and `AnchorStale`.
- Tests: `AnchorServiceTest` (the use case), `SandboxFileHeadAnchorTest` (the contract and every way a chain can be damaged),
  `ControlPlaneRollbackIT` (the real control plane against a restored database, a truncated and a corrupted anchor, an outage,
  and a crash between the local commit and the append).

## What is not built, and why

- **The anchor sequence in the lease, and a service that refuses a lower one.** Designed (a lease would carry the newest anchor
  sequence and a service would refuse a lower value than it has seen, in memory) and not built: it changes the signed lease
  statement, which every service verifies. Until it is built, services learn of a detection only by losing their lease.
- **Governed re-anchor** after a legitimate restore of the control plane (`ebenyra-recovery-reanchor/1`, two of two, then a new
  epoch above the anchor's). Documented in the runbook, not built: a detected rollback stays detected until a person acts.
- A production anchor, its credentials, retention and monitoring. A drill with real people.
- Refusal of every state change while the anchor is unavailable: only lease signing is guarded. A decision taken while the
  anchor is down cannot open a service, because the opening lease is refused.
- A catalogue of floors anchored at epoch boundaries: the commitment carries the log position, and the floors live in the
  log that it pins.

## Claims that are not made

No claim that a rollback is detected unless an independent anchor is deployed and was reachable when the state was committed.
The sandbox adapter proves the contract, not the independence. A restore of the control plane to a state before its first
commitment, or on a deployment with no anchor, is not detected.

## Consequences and rollback

Additive and off by default: one use case, one port pair, one sandbox adapter, a guard in `LeaseService` that does nothing
when no anchor is configured, and no migration. Rollback is to leave `EBENYRA_RECOVERY_ANCHOR_ENABLED` unset.

## Owner decisions of 2026-12-10

- The sandbox implementation is **accepted for development only**.
- The selection of a production anchor, the lease that carries a signed anchor sequence (and the service that refuses a lower
  one), and the governed re-anchor remain **release requirements** (RB-3, RB-4, RB-5).
- No production vendor is selected.

## Approval

Architecture approved by the owner on 2026-12-08; development implementation 2026-12-09. The choice of a production anchor
and the governed re-anchor remain open and need the owner.
