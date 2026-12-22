# C7: moderate-profile services (Reconciliation, Recovery Control)

## Change

Layout and profile are unchanged. Their sources differ from `f8f54e0` only in package references to the split shared
modules; their Dockerfiles copy `build`, `common` and `infrastructure` instead of `libs`.

No separate narrower Maven parent was created, which departs from the wording of T7.1: `services/parent` already
serves moderate services and Rich containers, and its dependency set is the former one with `libs/platform` replaced by
the four infrastructure modules. Removing any of them would change the services' bean sets, which the migration must
not do.

## Verification

- Recovery Control unit (158) and integration (202) tests and the Reconciliation and recovery E2E tests run in every
  local gate since C2 with no failures or skips; they cover its credentials and refusal codes.
- The image gate, including its independent control-plane database, the coordinated disaster-recovery drill and the
  per-database restore, passed on C2, C4, C5 and C6 and on this checkpoint's tree.

## Independent recovery and security review

No behavioural difference found in beans, filters, permissions, transport policy, admission and fencing, signed
statement canonicalisation and verification, or Recovery Control's independent cluster and credentials. One broken
Javadoc link (`LeaseSource`) is fixed here. ADR-020 and ADR-024 still cite `libs/platform` paths; C9 updates them.
