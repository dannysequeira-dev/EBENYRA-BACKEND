# ADR-001 — Identity realms and privacy

Status: **accepted** for development and the synthetic sandbox by the owner on 2026-12-30 (D012-2; [mandate](../../specs/012-identity-access-tenancy/owner-mandate.md)). Not a G3 or G6 approval. Legal advice is required before real people are registered.

## Question

Within which boundary is a person one identity? Joining several books of one tenant with one identity is required.
Sharing across tenants joins personal data of different customers and must not happen by default.

## Options

| Option | For | Against |
| --- | --- | --- |
| A. One player realm for the platform | One sign-in everywhere | Links people across licensees; one breach or lock reaches all; unclear controller |
| B. One player realm for each tenant | Several books with one identity; tenants stay separate | The same person has one identity for each tenant |
| C. One realm for each book | Strongest separation | Contradicts the requirement of several accounts for one identity |
| B+. As B, with extra realms for groups of books in a tenant | Handles jurisdictions or brands that may not know of each other | One more thing to set up; the realm of a book is fixed at first activation |

## Proposal

- B+. A tenant starts with one player realm. A book is assigned to exactly one realm before activation.
- Staff are in one platform realm, because platform staff and people who work for several tenants need one strong
  sign-in. All their authority is by grant for each tenant. A tenant sees only the staff that hold a grant with it.
- The two audiences are never in the same realm, and no link between a player and a staff subject is stored.
- No realm spans tenants. A shared realm needs an amendment with a legal basis for each side.
- The provider subject is stored by realm. Two realms may hold the same Google account without knowing of each other.
- Sign-in, registration and recovery name no other book or tenant. A brand page never says "you have an account at A".

## Consequences

A protection that must cover a person across tenants cannot be keyed on the subject. It needs person matching by S04
and S05 with its own legal basis. The same is true between two realms of one tenant: a protection does not cross them by itself, which speaks for one realm wherever the law allows it. A staff member of two tenants is one subject in S02: a lock of that subject affects both, so
only platform staff may lock it entirely, and a tenant ends grants and sessions for itself (see
[ADR-010, part](ADR-010-authorization-freshness.md)).

## Reversal

Splitting a realm later means new subjects and consent of the people. Joining realms later is worse. The choice is costly to
change once real people exist, and cheap before.

## Amendment 2026-12-30 (owner mandate)

One player realm for each tenant only; additional realms in a tenant (option B+) are not accepted and need a later decision. Details: [design closure](../../specs/012-identity-access-tenancy/design-closure.md).
