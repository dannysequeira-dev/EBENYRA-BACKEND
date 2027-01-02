# S02 — identity

**Partly implemented for the synthetic sandbox (Spec 012 checkpoint C2, slices A and B)** | Governance and identity | P0

Not production ready. No production, regulatory, availability or recovery-objective claim.

Source: Backend Architecture and Microservices v0.1 (03), §5, S02; functional mapping [D02](../../docs/domains/d02.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Authenticate human and service identities, sessions, MFA and authorized scopes.

## Architecture profile
**Moderate DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: OIDC/OAuth. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
IdentitySubject; Credential; ExternalIdentity; AuthSession; MFAFactor; RecoveryMethod; RoleAssignment; AuthAudit.

Private logical DB: `db_identity`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: RegisterLocalIdentity; BeginFederatedLogin; CompleteFederatedLogin; LinkExternalIdentity; RevokeSessions; SetMFA.

Published events: IdentityCreated; ExternalIdentityLinked; ExternalIdentityUnlinked; SubjectLocked; SessionsRevoked.

Collaborators: tenancy-policy; player-account. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Google OIDC issuer/audience/nonce/state/PKCE; link by issuer and subject, not email; recent reauthentication; cannot unlink last recoverable method; staff and player scopes separate.

Provider outage cannot create partial identities or bypass authentication; callback retry deduplicates.

## Implemented in C2 (slices A, B and C)

Player realms (materialized from the S01 directory, one per tenant) and the platform staff realm; registration and
verification; local passwords with Argon2id; sign-in with committed attempt reservations and limits per name, source and
realm; sessions; recovery by mail; password change and sign-out; TOTP (RFC 6238) with sealed secrets, recovery codes,
step-up and a limit of guesses per subject; known-browser cookie; Google OIDC (PKCE S256) with linking and unlinking;
lock and disable as containment; a durable outbox of security notices; purge; security epoch and closed mode; facts and
audit; staff passkeys; invitations of staff with a second factor at acceptance; the bootstrap and replacement with two
offline signatures (ADR-032); authentication again by mail link for a person without a second factor; a read of facts.
API [identity.v1](../../contracts/identity/identity.v1.openapi.json), operation
[runbook](../../docs/operations/identity.md). Database `db_identity`, JdbcClient only (ADR-027), package
`com.ebenyra.identity`. The libraries of ADR-029 are used by this service only, behind ports, with no filter chain.

Lock order: stored security epoch (shared), source and name (advisory), subject, session.

## Isolation without row-level security

`db_identity` has no row-level security, an exception to [ADR-008](../../docs/adr/ADR-008-multitenancy.md). A session,
token or federated flow is found by its digest before any tenant is known; the staff realm has no tenant; opening an
epoch, containment, the purge and the notice dispatcher act over every tenant. The consequence: a query that misses its
realm predicate is **not** stopped by the database. Isolation rests on the application, which carries a subject, a realm
or a digest in every query, and on the tests. Accepting this is an owner decision.

## Authorization (C3 slice A)

Permission catalog, roles, grants, access scopes, restrictions and expiry (migration V2); evaluation of a request into an
ES256 delegated context (`POST /evaluations`), standing authority, session checks and the public key set (`/jwks`). Owners
verify contexts with `infrastructure/delegated-context`. **No owner takes it yet.**

## Administration (C3 slice B)

Seeded role templates; role, grant and restriction commands with two persons where the design asks for it; delegation
limits; usable administrators; staff lock, unlock, enable, factor reset and bulk session revocation; invitations with
structured grants; tenant recovery key, statements and recovery administrators (migration V3); the security chain and the
feeds that S01 witnesses. Not built: the import after a restore, the attestation path after a restore and the clearing of
an alarm. See `specs/012-identity-access-tenancy/evidence/c3.md`.

Configuration (all empty by default, which gives nothing):

- `EBENYRA_SIGNING_KEYS_FILE`, `EBENYRA_SIGNING_ACTIVE_KEY`: a mounted JWK set of private P-256 keys and the identifier
  of the one that signs. Rotation: add the new key to the file, restart, wait at least 60 s, make it active, restart, and
  remove the old key after 30 s or more. No key material is in this repository or an image.
- `ebenyra.identity.presenters.<caller>.targets.<service>`: the permissions a workload may ask for a target.
- `ebenyra.identity.askers.<caller>`: the permissions a workload may ask standing authority and session checks about.

## What does not work yet

- **Nobody can be invited by staff:** the authority that C3 will answer for is not there, and the port answers no. Staff
  come by the bootstrap only, and this repository names no authority keys, so no image of it accepts a statement.
- Passkeys of players (ADR-029), and refresh token families for native clients (C2b, deferred).
- **A deployed sandbox registers nobody:** S01 has no active book or verified host, and no mail service or Google
  client is configured. The synthetic mailbox, provider and authenticator exist in the tests only.
- Release of held subjects. No deployed caller holds
  `identity:containment`, `identity:bootstrap` or `identity:facts`.
- A provider sign-in counts as recent only with an `auth_time` of the last 5 minutes. Without it the person confirms by
  a mail link or uses the second factor.
- Account-bound player permissions are never given: S03 does not name accounts before C4.
- Nothing relays the facts; readers ask for them. A restore of S01 is witnessed by digest; the import after it is not built.
