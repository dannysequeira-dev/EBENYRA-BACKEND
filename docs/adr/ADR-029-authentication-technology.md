# ADR-029 — Authentication technology of S02

Status: **accepted** for development and the synthetic sandbox by the owner on 2026-12-30 (D012-3, D012-21; [mandate](../../specs/012-identity-access-tenancy/owner-mandate.md)). Not a G3 or G6 approval.

## Constraint

No own cryptography or protocol. No new infrastructure without a decision. The versions and the exact support of each library
must be confirmed in C0 against its documentation: most standards and vendor pages could not be opened while this was written
([VG-1](../../specs/012-identity-access-tenancy/references/source-notes.md)). Library facts below that rest on general knowledge are marked with *.

## Options

| Option | For | Against |
| --- | --- | --- |
| A. S02 in Java with Spring Security components | Same runtime, gates and operation as every service; grants and sessions in the same transactions; ADR-013 names S02 | We operate a sensitive service; sign-in flows are ours to test |
| B. External product (for example Keycloak), self-hosted | Mature flows and administration | New infrastructure, second database and upgrade path; its model has no book, scope of all books or two-person rule, so S02 is still needed; two sources of sessions |
| C. Hosted provider | Least to operate | Personal data at a third party, cost, dependence; conflicts with self-hosting |
| D. S02 as a full OAuth authorization server | Standard interface for third-party clients | No such client exists. The browser flow does not need it |

## Proposal: A

| Need | Choice | Note |
| --- | --- | --- |
| Password hash | Argon2id through Spring Security's encoder | Needs BouncyCastle*, a new library with its own update duty. Parameters by measurement in C2, starting from the published recommendation, which must be read first. Encoded form holds parameters |
| Fallback | PBKDF2 of the JDK | Only if the owner refuses the library |
| Breached or common passwords | A bundled list of common passwords | An online check sends data about a password outside and is not proposed |
| Google | Spring Security OAuth2 client and JOSE | Issuer from configuration, with metadata read at start |
| Signing | Nimbus JOSE through Spring Security* | ES256 |
| Passkeys | Spring Security WebAuthn* | Confirm that its store can be a port over our tables and that it supports several relying party names |
| TOTP | A small use of `javax.crypto.Mac` following RFC 6238, tested with its published vectors, or a reviewed library | It is a standard algorithm of few lines, but still ours to maintain. Decide in C2 |
| Random values | `SecureRandom`, 256 bits | |

S02 uses these as libraries behind ports, in `adapter.out`. The servlet filter chain of Spring Security is not installed in
any service: `ServiceAuthFilter` stays the only entry (its fail-closed start is pinned by tests). C2 begins with a test that shows
that the components work without it. If they do not, this ADR comes back to the owner.

## Passkeys and custom domains

A passkey belongs to a relying party name, which is a domain. A passkey made at brand X's domain does not work at brand Y's, though the
identity is the same. Staff use one fixed host and are not affected. Player passkeys are therefore **deferred** (gap G-06):
players get password, Google and TOTP. This also avoids a promise that a second brand would break.

## Google and custom domains

Google wants each callback address registered*. Every verified brand domain needs one. Proposed: one client for each tenant and exact
addresses, so that the consent page shows the brand of that tenant and one tenant's problem stays there. The number of
domains is then limited by the provider and the registration is manual work at activation. The alternative, one central callback host,
needs a signed, single-use handoff to the brand host.

## Consequences

- Argon2id uses memory on purpose. S02 needs a fixed number of concurrent hashes, a queue with a deadline, and a memory limit that fits
  both. Beyond it: `503` with a retry, never a weaker hash.
- Dependencies: Spring Security (crypto, OAuth2 client, JOSE, WebAuthn), Nimbus, BouncyCastle. All enter only S02, except JOSE verification,
  which enters `infrastructure/delegated-context`. A rule of the architecture gate keeps the rest out of other modules.
- Leaving option A later is possible for sign-in, since passwords carry their format. Grants and contexts are our own model in every option.

## Amendment 2026-12-30 (owner mandate)

Versions and support are confirmed in C2 before use. A reviewed adjustment within Java and Spring is allowed if it weakens no property. Details: [design closure](../../specs/012-identity-access-tenancy/design-closure.md).
