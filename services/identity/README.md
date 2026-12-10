# S02 — identity

**Design only** | Governance and identity | P0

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

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
