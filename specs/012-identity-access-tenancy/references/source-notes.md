# Spec 012 — source notes and verification gaps

Written 2026-12-29. Repository sources are cited by path. External sources are split into what was read in this
session and what was not.

## Repository authority

| Source | Used for |
| --- | --- |
| `.specify/memory/constitution.md` II, V, VI, VII, VIII | Ownership, fail closed, distributed contracts, maker-checker, approval before implementation |
| `docs/adr/ADR-013`, `ADR-014`, `ADR-015`, `ADR-016` | Runtime, private databases, synchronous guards and outbox, local platform |
| `docs/adr/ADR-018` (Amendment 1), `ADR-027` | Profiles of S01, S02, S03 and the gateways; ORM-first allowed in S01 and S03, JDBC in S02 |
| `docs/adr/ADR-019`, `ADR-020`, `ADR-023` | Financial recovery; what a restore can and cannot reveal |
| `docs/adr/ADR-028` | Fact transport; the broker stays disabled; four publishers only |
| `docs/adr/README.md` | ADR-001, 005, 008, 010 and 011 are open; no record exists for them |
| `services/{tenancy-policy,identity,player-account}/README.md`, `docs/domains/d01.md` to `d03.md` | Authority, invariants, acceptance scenarios |
| `docs/delivery/mandatory-launch.md`, `gateway-realtime.md`, `casino-integration.md` | Owner-required launch scope |
| `docs/delivery/release-blockers.md`, `release-gates.md` | RB-1 to RB-15, G0 to G6 |
| `specs/002-foundation/` | F0 tasks 01, 03, 04 (part) and F0-G01 to G04 that this slice addresses |
| `specs/011-odds-pricing-realtime/scope.md`, `contracts/staff-ticker.md`, `remaining-gaps.md` | Sandbox sessions, token forwarding decision, open gaps |

## External sources read in this session

Read on 2026-12-29 through the page-reading agent.

| Page | What it states | Limit |
| --- | --- | --- |
| docs.spring.io, Spring Security reference, Passkeys (7.2.1) | Passkey support is the module `spring-security-webauthn`; JDBC persistence through `JdbcPublicKeyCredentialUserEntityRepository` and `JdbcUserCredentialRepository`; registration requires a CSRF token | The page is for 7.2.1, not for the version that the pinned Spring Boot 4.1.3 manages |
| docs.spring.io, Spring Security reference, Password Storage | `Argon2PasswordEncoder` "requires BouncyCastle"; tune the work factor to about one second; run a dummy comparison when the user is unknown | Page truncated. A Password4j based encoder added in 7.0 was seen only in a summary |
| docs.spring.io, Spring Boot managed coordinates (4.2.0) | `spring-security-core` and `spring-security-oauth2-jose` are managed (7.2.0) | The page is for 4.2.0. The versions that 4.1.3 manages, and whether the WebAuthn module and its transitive libraries are managed, were **not** verified. BouncyCastle appeared absent, from a summary only |

## External sources read on 2026-12-30 (C0)

Through the page-reading agent; "summary" means that only a model summary of that part was returned.

| Source | Confirmed | Limit |
| --- | --- | --- |
| RFC 9700 2.1, 2.1.1, 2.4, 2.6 | PKCE (recommended for confidential clients), exact redirect matching, no password grant | 4.14 summary |
| RFC 8725 3.1, 3.2, 3.8, 3.9, 3.11 | Algorithm allow list, issuer and audience validation, explicit typing recommended | |
| RFC 9106 4 | Argon2id recommended sets: t=1, p=4, m=2 GiB; t=3, p=4, m=64 MiB | |
| OWASP Password Storage | Argon2id minimum m=19 MiB, t=2, p=1 | |
| RFC 6238 4, 5.2, App. B | 30 s step, at most one step of delay, a step is accepted once | |
| RFC 8785 3 | Canonical JSON rules (not adopted: see F012-06) | |
| OpenID Connect Core 2 | `sub` is stable and never reassigned in an issuer; nonce verification | 3.1.3.7 summary |
| Google OpenID Connect and web server pages | `sub` as the user key; redirect URI matched exactly | Validation rules (HTTPS, no wildcard, public suffix) summary; no published count limit found |
| NIST SP 800-63B-4 2, 3.1.1.2 | AAL2 inactivity up to 1 h; single-factor passwords at least 15 characters, with MFA at least 8, no composition rules, blocklist | |
| W3C WebAuthn Level 3 7 | Challenge, origin, RP ID hash, user verification | Summary only; the library performs these checks and tests must show refusals |

Still not read: RFC 8693, 7662, 7636, 9207, the browser-based apps draft.

## External sources that could not be read on 2026-12-29 (verification gap VG-1)

Web search and page reads of these were refused by the permission mode of the session. They were not requested again
and no other route was tried. What the specification says about them comes from the general knowledge of the author
and is **unverified** until checkpoint C0 reads them (task T003).

| Source | Statement in this package that depends on it |
| --- | --- |
| RFC 9700, OAuth 2.0 Security Best Current Practice | PKCE for the federated client, exact redirect matching, refresh rotation and reuse handling, no password grant |
| RFC 8725, JSON Web Token Best Current Practices | Algorithm allow list, explicit `typ`, audience and issuer checks |
| RFC 8693, Token Exchange | Shape and meaning of the `act` claim |
| RFC 7662, Token Introspection | Trade-off of caching an introspection answer |
| RFC 7636, RFC 9207 | PKCE; issuer identification in the authorization response |
| RFC 9106 and the OWASP password storage guidance | Argon2id parameters |
| RFC 6238 | TOTP window and one-time acceptance of a time step |
| W3C Web Authentication | Passkey verification, user verification flag, signature counter |
| NIST SP 800-63B revision 4 | Assurance levels, reauthentication limits, password and recovery rules |
| OpenID Connect Core; Google OpenID Connect documentation | ID token validation; `sub` as the stable key |
| draft-ietf-oauth-browser-based-apps | Backend-for-frontend recommendation; its publication status |

No numeric value in this package is presented as a value required by one of these sources. Values are proposals of
this specification and are listed as such in [decisions](../scope.md#pending-owner-decisions).
