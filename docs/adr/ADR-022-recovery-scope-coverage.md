# ADR-022 — Recovery scope coverage (closes N3)

- Status: **proposed; option 1 (declared scopes) is implemented in V7 under the delivered scope, option 2 is not
  approved or built; the evidence document gained a `scopes=` line, absent when no list is declared.** Amends the
  ADR-020 choice that the control plane cannot know which scopes exist. This status is a decision pending owner
  confirmation: the owner has not approved this ADR.
- Date: 2026-12-07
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
   manifest plus any declared ones, and a declaration may add but never remove. Limits: a restore of nothing
   (checkpoint 0) has no manifest; scopes created after the checkpoint appear only in a declaration.
3. **A tenancy registry service.** Needs its own ADR and a decision on ownership; not proposed now.

## Recommendation

Build option 1 now. Adopt option 2 after owner approval because it changes a canonical format. Detection rules for both:
a missing scope blocks eligibility (`SCOPE_NOT_EXAMINED`); a run for a scope outside the expected set is refused
(`SCOPE_UNEXPECTED`); a duplicate run is superseded by the run ordering of the control plane; a scope whose newest
run is for another checkpoint or epoch is stale and does not count. When completeness cannot be established, the incident
is not eligible.

## Approval

Pending.
