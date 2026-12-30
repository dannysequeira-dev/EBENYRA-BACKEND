# S03 player-account — proposed contract

Owner of the commercial relationship between one identity and one book. It is never a writer of money, wagers, limits,
odds, risk, KYC or protection.

## Conceptual model

```mermaid
erDiagram
  PLAYER_ACCOUNT ||--|{ STATUS_CHANGE : records
  PLAYER_ACCOUNT ||--o{ ACCOUNT_RESTRICTION : "is limited by"
  PLAYER_ACCOUNT ||--o| PROFILE : has
  PLAYER_ACCOUNT ||--o{ PREFERENCE : has
  PLAYER_ACCOUNT ||--o{ CONTACT_REFERENCE : "is reached by"
  PLAYER_ACCOUNT ||--o{ AGENT_ASSIGNMENT : "is assigned, over time"
  PLAYER_ACCOUNT ||--o{ EXTERNAL_REFERENCE : "points to"
  PLAYER_ACCOUNT ||--o{ PRIVATE_READ : "is looked at"
```

The service card names both `Player` and `BookMembership`. Here the account **is** the membership: it exists only for
one book and has one lifecycle, so a second record would only repeat its state. The history of joining, leaving and
returning is in `STATUS_CHANGE`.

| Example | Identity | Tenant, book | Account | Number |
| --- | --- | --- | --- | --- |
| Player Z in book A | Z | T, A | own UUID | 1001 |
| Player Z in book B | Z | T, B | own UUID | 2001 |
| Player Z in book C | Z | T, C | own UUID | 3001 |

The UUID is the identity for every service, and fits `player_ref` of Wallet. The number is for people. It is unique
in the book, never reused, and says nothing about agent, value or time.

## Consistency boundary

One aggregate, `PlayerAccount`, with its restrictions and history.

| Invariant | Protection |
| --- | --- |
| One account for a subject in a book | `UNIQUE (tenant_id, book_id, identity_subject_id)`, closed ones included. The insert uses `ON CONFLICT` and returns the existing account |
| Number unique in the book | `UNIQUE (tenant_id, book_id, account_number)` |
| Tenant, book, subject and number never change | No update right on these columns, and a trigger |
| A transition is legal and has history | Conditional update on version; history and fact in the same transaction |
| Each restriction is lifted by its own authority | Source and class are part of the restriction; both people must hold the permission in that class; the rule is in the domain |
| Lifting takes two people | `CHECK` on the two subjects, digest of the request |
| One agent at a time | Exclusion constraint on account and period |

The uniqueness key contains the tenant although book and subject imply it. It keeps every query and index inside a
tenant.

## States

```mermaid
stateDiagram-v2
  [*] --> OPEN : join
  OPEN --> RESTRICTED : first restriction
  RESTRICTED --> OPEN : last restriction lifted
  OPEN --> SUSPENDED : suspend
  RESTRICTED --> SUSPENDED : suspend
  SUSPENDED --> OPEN : lift, two people, no restriction left
  SUSPENDED --> RESTRICTED : lift, two people, restrictions left
  OPEN --> CLOSED : close
  RESTRICTED --> CLOSED : close
  SUSPENDED --> CLOSED : close, two people
  CLOSED --> SUSPENDED : reopen by staff, two people, only if closed BY_STAFF, no protection, something outstanding
  CLOSED --> OPEN : reopen by staff, two people, only if closed BY_STAFF, no protection, nothing outstanding
```

- **Closing records who and why**: `BY_PLAYER`, `BY_STAFF` or `PROTECTIVE`, with a reason code. The player can ask to close in every state; if the account is suspended the request
  is kept and staff decide.
- **Joining again does not reopen.** The player gets `ALREADY_CLOSED`. An account closed for fraud must not come back by a click, and a person who closed it to stop gambling must
  not be back in minutes. Whether and after how long a player may return by themselves is a house and protection rule that nobody has given (gap G-21).

- `OPEN` means that the relationship exists. It does **not** mean that the player may wager, deposit, withdraw or play.
- `RESTRICTED` lists what is not allowed. `SUSPENDED` allows signing in, reading history, protective actions and
  asking to close.
- `RECOVERY_HOLD` is a flag beside the state. After a restore it makes every account read-only until released.
- Closing ends the relationship and no obligation. Balances, open wagers and records remain with their owners. This
  spec has no owner to ask about them, so a closed account keeps `obligations: UNKNOWN` and nothing is deleted.

## What a player can do

By usable state of the **book**. The state of the account can only take away.

| | Draft | Active | Suspended | Closing | Closed |
| --- | --- | --- | --- | --- | --- |
| Sign in at its domain | no | yes | yes | yes | yes, while the domain is verified |
| See events and prices | no | yes | yes, as published | no | no |
| Join | no | by policy | no | no | no |
| Read own account and its history | no | yes | yes | yes | yes |
| Change preferences | no | yes | yes | no | no |
| Limit or protect oneself, ask to close | no | yes | yes | yes | not needed |
| Balance, wagers, withdrawal | **not offered in any state by this spec** | | | | |

No route to a financial service exists, so a player cannot see a balance here (gap G-22). Staff keep reading accounts of a closed book for audit and complaints.
Self-protection means asking S03 for a protective restriction of the own account; it takes effect at once. The answer says that it covers **this account only**, without naming others. It also puts a request for a
protective case before the officers of tenant scope, with an alert. They open a case; a request cannot be declined and a case cannot be ended in this spec (F012-03). While a request or case is open, every **new** account of the identity in the realm opens as `RESTRICTED`. Whether it should reach the other existing accounts by itself is a protection rule that nobody has given (gap G-25).

## Lifecycles kept apart

| Lifecycle | Owner | Ends when | Effect on the account |
| --- | --- | --- | --- |
| Subject | S02 | disabled | none on the state; the person cannot sign in |
| Credential | S02 | changed, revoked | none |
| Session | S02 | time, sign-out, lock | none |
| Account and membership | S03 | closed | none on the identity |
| Protection, KYC | S04, S05 | their rules | through eligibility, never by a write into S03 |

## Opening

1. The player is signed in at a verified domain of the book. The context proves subject, tenant and book.
2. S03 reads the effective policy at S01 (registration allowed, terms version), before the transaction.
3. One transaction: insert or return the account, history, accepted terms version, fact, receipt.
4. Eligibility is unknown, so the account is `OPEN` and can do nothing that needs eligibility.

There is no saga between S02 and S03. An identity without an account is harmless, and a retry gives the same account. A
wallet is not opened (D012-11). If the owner approves that later, it is a persisted step with its own state and never a
condition of `OPEN`.

Staff can invite a person to a book. The invitation goes through S02; the account is opened only when the person
accepts. Staff never receive or set a password.

## Eligibility

`POST /internal/v1/player-accounts/{id}/eligibility` with the operation: `WAGER`, `DEPOSIT`, `WITHDRAW`, `CASINO`,
`PROMOTION` or a named product.

```json
{
  "accountId": "…", "operation": "WAGER", "outcome": "UNAVAILABLE",
  "checks": [
    {"authority": "S03", "outcome": "PERMITTED", "version": "7", "asOf": "…", "validUntil": "…"},
    {"authority": "S05", "outcome": "UNAVAILABLE", "code": "NOT_MATERIALIZED"}
  ],
  "asOf": "…"
}
```

- Order of outcomes: `DENIED`, `EXPIRED`, `UNKNOWN`, `UNAVAILABLE`, `PERMITTED`. The result is the first that occurs.
- Each authority states its version and validity. S03 combines and never replaces an answer.
- Withdrawals and settlement of what already exists are judged by their own rules. A denial to wager must not trap a
  player's funds: S03 reports the answer for each operation separately.
- An authority that does not exist answers `UNAVAILABLE` with `NOT_MATERIALIZED`. No setting, test profile included,
  makes it `PERMITTED`. Tests use a synthetic authority that is a separate process with synthetic data.
- The snapshot is a composition for display and pre-checks. An owner that commits money or a wager asks the
  authorities itself at commitment (constitution V).
- S05 and S04 are asked with the subject as well as the account, so that a protection can cover every account of the
  subject in the realm. A person with two subjects is a matter for S04 (gap G-08).

## Staff operations

| Call | Permission | Two people |
| --- | --- | --- |
| Search and read, masked | `players:read` | no |
| Reveal a contact field, with reason | `players:reveal` | no, audited and limited |
| Change approved profile fields | `players:profile.write` | no |
| Restrict, suspend | `players:restrict` | no |
| Lift a `COMMERCIAL` restriction or suspension, reopen | `players:release` | yes, both |
| Close for a player | `players:close` | yes |
| Open a protective case, restrict its accounts | `players:case.open` (TENANT), `players:restrict` | no |
| Assign an agent reference | `players:agent.assign` | yes |
| End sessions, lock the identity | belongs to S02 | no |

A support person of book B who opens Z's account learns nothing about A or C. S03 shows "other accounts of this
identity" only to `players:cross-book.read`, which has tenant scope. Ending sessions or locking acts on the identity in
all books. Support of one book may do it ([who may lock whom](identity.md#subject-states)); the screen says that it works everywhere and names no other book.

**Classes of restriction.** `COMMERCIAL`, `COMPLIANCE`, `PROTECTIVE`. Only `COMMERCIAL` can be lifted. The other two stay until S04 and S05 own their release ([F012-03](../design-closure.md#f012-03-protective-authority)). Tenant officers place them.

**A protective case.** A protection usually concerns the person and not one book. An officer with tenant scope opens a case, S03 lists the accounts of that identity, and the officer
restricts each. Every account gets its own command, authority check, history and result under the same case number, so nothing spreads by itself, and a failure in one is visible and repeated. While a case
is open, a new account of the same identity in the realm opens as `RESTRICTED`. Joining, self-protection and opening a case lock the same row for the identity in the realm, so that none slips past the other.

**Restore.** Restrictions placed after the backup are lost, and S03 cannot list them. `RECOVERY_HOLD` keeps every account closed, but its release cannot bring them back (gap G-24). After a restore new account numbers start behind a gap larger than
what can have been issued since the backup.

## Agents

`AGENT_ASSIGNMENT` holds an opaque `agentRef`, the book and a period. Master agents, agents, subordinates, their
hierarchy, portfolio visibility, commissions and credit are not modelled here. A later spec names the owner of the
hierarchy; until then no permission is evaluated by hierarchy and the role templates for agents cannot be granted
(D012-19).

## API

Player, through the gateway: `GET /me/account`, `POST /me/account` (join), `GET` and `POST /me/preferences`,
`POST /me/account/protection`, `POST /me/account/closure`. The account comes from the context and never from the request. Staff:
`/internal/v1/player-accounts...`, with the scope of one book, or of the tenant for cases. For S02 in a recovery: `subject-security`. Refusals: `ALREADY_CLOSED`, `RESTRICTED_BY_OWNER`,
`SAME_PRINCIPAL`, `STALE_VERSION`, `REGISTRATION_NOT_ALLOWED`, `RECOVERY_HOLD`.
