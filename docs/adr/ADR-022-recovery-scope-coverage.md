# ADR-022 — Recovery scope coverage (N3)

- Status: **option 2 approved by the owner; implemented at development level (manifest format `ebenyra-backup/3`,
  `expectedScopes`), with limits that keep N3 open as a production blocker.** Option 1 (declared scopes) stays and
  now only adds to what a manifest states. Option 3 is not proposed. Live scope inventories of the services (the
  design below) are **not built**.
- Date: 2026-12-07; option 2 approved and built 2026-12-09
- Owner: Danny Sequeira
- Affects: S28 recovery control plane, backup manifest, `scripts/dr`, S29 reconciliation

## Context

Eligibility requires that each scope that has a recovery run is resolved. A scope that nobody ran is not seen
(known limit N3). No authoritative scope registry exists: `services/tenancy-policy` is a README only, and the
constitution forbids a speculative new source of truth.

## Options

1. **Declared scope list in the restore declaration.** Buildable inside ADR-020. It is signed into the evidence digest
   so that the two authorities attest to it, but the operator still chooses the list. It does not close N3.
2. **Expected scopes in the backup manifest (`ebenyra-backup/3`, `expectedScopes`).** The backup procedure enumerates
   the distinct tenant and book values from the scratch copies of the Wallet, Ledger and Transactions databases; the
   independent verifier recomputes them; the control plane requires a counting newest run for every scope in the
   manifest plus any declared ones, and a declaration may add but never remove.
3. **A tenancy registry service.** Needs its own ADR and a decision on ownership; not proposed now.

## Decision (option 2, as built)

### The manifest

`ebenyra-backup/3` is `ebenyra-backup/2` plus one object between `consistency` and `verificationReportDigest`:

```
"expectedScopes":{"derivation":"distinct-tenant-book/1",
  "sources":[{"name":"ledger","count":N,"digest":"..."},{"name":"wallet",...},{"name":"transactions",...}],
  "scopes":["<tenant uuid>.<book uuid>", ...],"digest":"..."}
```

- `scopes` is the union of the three sources: lowercase `tenant.book`, sorted by code unit, without duplicates, at most
  200 (provisional technical limit, not an approved value). `digest` and each source digest are SHA-256 over each scope
  followed by a line feed (of nothing when there is none). Each source count is at most the size of the union and the
  union is at most their sum.
- **The format is not chosen by the writer.** A manifest that carries `expectedScopes` is a third manifest, and one that
  does not is a second one; each has exactly one encoding. A second manifest that carries scopes, a third one that
  lacks them, and a relabelled one are all `MALFORMED_MANIFEST`. A second manifest is **never reinterpreted**: what its
  set held is *unknown*, which is not an empty list (`BackupManifest.expected()` is empty for it, and a third manifest
  of a set with no scope states an empty list, which is another manifest with another digest).
- `scripts/dr/scopes.sql` is the one versioned statement per source. The tables are: Ledger `journal`; Wallet
  `wallet_account`, `fund_hold`, `wallet_movement`, `command_receipt`, `operation_claim`, `hold_decision`,
  `unfreeze_request`; Transactions `money_operation`, `reservation`, `intent_decision`. Outbox tables are left out
  because they repeat these. Changing a list changes what a manifest means and needs a new derivation version.

### Derivation, verification and registration

- `backup-coordinated.sh` reads the scopes from its scratch copies, writes the three lines and the union into the
  verification report, and states them in the manifest. It fails if a read is refused, a value is not a lowercase
  `tenant.book`, or there are more than 200.
- `verify-backup.sh` restores the dumps into scratch databases of its own, reads the scopes again with the same
  statements, and refuses unless the manifest contains exactly the object that it computed. The attested report digest
  also covers those lines, so a verifier that computes other scopes attests another digest (`VERIFICATION_MISMATCH`).
  **Honesty on independence:** the verifier shares `scopes.sql` and `lib.sh` with the backup job. What is independent is
  the procedure (another credential, its own scratch copies restored from the dumps), not the code. The Java port used
  by the drill (`DrillBackup`) reads the same `scopes.sql`.
- The control plane reads no dump. At registration it recomputes what it can from the manifest alone: the union is
  sorted and distinct, its digest recomputes, the counts of the sources agree with its size. A list that is tampered
  with and not consistent in itself is refused; one that is consistent in itself (a scope removed or added, with its
  counts and digests rewritten) is **kept pending and caught only by the verifier's recomputation**. A restore that
  declares such a checkpoint relies on that verification having been done.

### Eligibility

- A restore declaration records where the expected scopes came from (`scopeBasis`):
  - `MANIFEST`: the declared checkpoint is a third manifest. Its scopes, and those of the newest registered third
    manifest (the floor, see below), are expected.
  - `FLOOR`: the declared checkpoint is a second manifest, or nothing is restored (checkpoint zero), but a registered
    third manifest exists. The scopes of the newest one are expected.
  - `NONE`: no registered manifest states scopes. Behavior and evidence document are exactly as before.
- Required scopes are the **union** of the expected and the declared ones. A declaration can only add. A run, and a
  ticket, for a scope outside the union is refused (`SCOPE_UNEXPECTED`), and the incident cannot be frozen while a
  required scope has no newest run that counts for the declared checkpoint and the epoch (`SCOPE_NOT_EXAMINED`). A
  manifest that states no scope leaves nothing to run: the empty set passes.
- The expected scopes and the basis are copied into the incident when the restore is declared (migration V14), so that
  registering another checkpoint later cannot change what the authorities signed. The database refuses to change them
  afterwards.
- **Coverage** (`scopeCoverage` in the incident view, `coverage=` in the evidence document):
  - `VERIFIED_FROM_MANIFEST`: the declared checkpoint is a third manifest **and every service that states scopes
    (Ledger, Wallet, Transactions) is restored from it**. This is a statement about the scopes that the restored set
    held. It is not a statement that no other scope exists.
  - `DECLARED_ONLY`: the operator listed scopes and nothing stronger holds (a second manifest, a floor, or a service
    that survived the restore).
  - `UNKNOWN_LEGACY`: nothing states which scopes exist. A scope that nobody ran is not seen.
- The evidence document gains `expected-scopes=` and `coverage=` lines **only** when a third manifest is involved
  (basis `MANIFEST` or `FLOOR`); an incident that no third manifest touches has the same document, byte for byte.

### Checkpoint zero

Nothing is restored, so no manifest names the set. The floor is the expected scopes of the newest registered third
manifest: those scopes still need a run, and a floor that states none passes. Coverage is `UNKNOWN_LEGACY`.

## What this does not close (N3 stays a production blocker)

1. **Scopes created after the checkpoint.** A third manifest states the scopes of the set. A scope that exists only in a
   service that was not restored, or that was created after the backup in a service that is restored (and lost by the
   restore), is in no manifest. With a restore of Transactions only, the Wallet and the Ledger survive with scopes that
   no manifest states; the coverage is then `DECLARED_ONLY` or `UNKNOWN_LEGACY`, never `VERIFIED_FROM_MANIFEST`, and
   only the operator's declared list can add them.
2. **No live inventory.** Nothing asks the services which scopes they hold now. The design below is not built, so an
   incident whose scope appears between the declaration and eligibility is not noticed: a run for such a scope is
   refused (`SCOPE_UNEXPECTED`) because the required set is fixed at the declaration, and the operator has to start a
   new incident whose declaration lists it. A missing or unavailable inventory therefore cannot make an incident
   ineligible, because no inventory exists to be missing.
3. **Incomplete scope derivation.** `scopes.sql` lists tables, not a structural guarantee. A table that states a tenant
   and a book and is not listed, or a future table, hides its scopes from the manifest. The derivation is a floor on
   what the dumps hold.
4. **A second manifest** states nothing. Only the floor of a later third manifest helps, and with none the behavior is as
   before (`UNKNOWN_LEGACY`).
5. The verification of the third manifest is as independent as the procedure, not the code (see above).
6. The limit of 200 scopes is provisional. A deployment that holds more cannot produce a manifest.

## Next slice, not built: live scope inventories

The design that would close items 1 and 2 for surviving services, recorded so that it is decided once:

- Wallet, Ledger and Transactions each expose a read-only `GET` of their scopes (the distinct tenant and book of the same
  tables as `scopes.sql`) behind a narrow permission, as the receipt endpoints of ADR-024 do. It writes nothing and
  returns a count, a digest and the scopes, bounded by the same limit (a larger answer is `EVIDENCE_LIMIT`).
- Reconciliation relays each answer as `ebenyra-recovery-scope-inventory/1` (incident, epoch, participant, restored
  flag, count, digest, scopes), a new evidence kind with its own summary columns in the control database.
- The control plane then requires an inventory from every participant that states scopes (a missing or unavailable one
  is `SCOPE_INVENTORY_MISSING`, and the incident is ineligible), checks that the restored flag agrees with the
  declaration, and adds every inventoried scope to the required set. Only then could a restore that leaves a service
  running be `VERIFIED_FROM_MANIFEST`, and even then not complete without a source that does not depend on the
  databases themselves.

## Approval

The owner approved option 2 on 2026-12-09. The limits above are not approved scope and are not hidden by that approval.
