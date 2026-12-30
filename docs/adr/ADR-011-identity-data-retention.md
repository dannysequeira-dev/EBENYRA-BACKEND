# ADR-011, part — Classification and retention of identity data

Status: **accepted** for development and the synthetic sandbox by the owner on 2026-12-30 (D012-8; [mandate](../../specs/012-identity-access-tenancy/owner-mandate.md)). Not a G3 or G6 approval. No period is proposed: they are legal decisions. Until they
exist, only synthetic people may be registered.

| Class | Data | Owner | Protection | At the end of its period |
| --- | --- | --- | --- | --- |
| Secret | password hash, TOTP secret, digests, signing key | S02 | never read through an API; TOTP encrypted with a key outside the database; signing key outside the database | destroyed |
| Identifying | email, provider subject, name, contact | S02 for sign-in, S03 for the account | masked in lists, reveal audited, encrypted storage | removed, subject identifier stays |
| Pseudonymous | subject, account, session identifiers | S02, S03 | access by grant | kept as long as records that refer to them |
| Security record | attempts, decisions, sessions, grants | S02 | append-only, no contact data | by period |
| Commercial history | states, reasons, agent references | S03 | append-only | by period |
| Organization | tenants, books, policies | S01 | append-only | kept |

Rules proposed now:

- A request to erase removes identifying values in S02 and S03 and keeps the opaque identifiers, so that financial and
  audit records stay whole. Whether that satisfies the law of each jurisdiction is a question for counsel.
- Erasure is not carried out while a protective or compliance restriction is active, nor after an account was closed by the player or for protection as long as no rule for return exists (G-21), subject to legal advice. Otherwise a person could erase themselves, register again and be free of
  the protection. Counsel decides whether a keyed match value may be kept after that.
- A free text reason must not hold personal data. The screen says so; it cannot be enforced.
- Backups hold erased values until they expire. After a restore, erasures made since are applied again from a list of subject
  identifiers that is kept with the backup manifest.
- Short-lived rows (challenges, states, used tokens, ended sessions) are removed in bounded batches some time after they
  expire. That time must be longer than the reuse checks that need them.

## Amendment 2026-12-30 (owner mandate)

Accepted for synthetic data only. No retention period is set; real personal data stays blocked pending legal review. Details: [design closure](../../specs/012-identity-access-tenancy/design-closure.md).
