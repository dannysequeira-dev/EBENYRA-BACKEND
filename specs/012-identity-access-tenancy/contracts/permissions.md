# Permission catalog, roles and two-person actions — proposed

Services define what a permission means and name it (ADR-018). S02 keeps the versioned catalog of those names with the
attributes below. A name that is not in the catalog cannot be granted. Values are proposals (D012-20).

## Attributes

| Attribute | Values |
| --- | --- |
| Audience | `PLAYER`, `STAFF`, `INTEGRATION`, `WORKLOAD` (never granted to a person) |
| Scope kind | `PLATFORM`, `TENANT`, `BOOK` |
| Risk class | `READ`, `NORMAL`, `SENSITIVE` (recent authentication), `CRITICAL` (recent authentication and two people) |
| Book states | in which usable states of the book it works |
| Counts for two people | whether a holder can request, approve or carry out a part of a two-person action |

**One person must not create both halves.** Whoever may give a permission that counts for two people could otherwise invite two subjects of their own. So a grant, invitation or role with such
a permission is `CRITICAL` in **every** scope. They are: `*.approve`, `*.lift`, `*.unlock`, `*.enable`, `*.factor.reset`, `identity:grant.write`, `identity:grant.confirm`, `identity:role.*`,
`identity:integration.write`, `identity:recovery.attest`, `tenancy:book.activate`, `tenancy:book.configure`, `tenancy:policy.write`, `tenancy:org.write`, `tenancy:domain.write`,
`players:release` (commercial only), `players:close`, `players:agent.assign`, `models:write` and `models:approve`. Two subjects are still no proof of two people (R-04).

## Existing permissions

Names from the code. The catalogue services list them in their YAML files.

| Permission | Owner | Audience | Scope | Risk | Book states |
| --- | --- | --- | --- | --- | --- |
| `experience:read` | S35 | PLAYER | BOOK | READ | active, suspended |
| `trading:read`, `trading:ticker`, `board:read` | S13, S35, S14 | STAFF | BOOK | READ | all |
| `trading:instruct` | S13 | STAFF | BOOK | NORMAL | active |
| `trading:publish` | S13 | STAFF | BOOK | NORMAL | active |
| `board:write` | S14 | STAFF | BOOK | NORMAL | active |
| `publications:write` | S14 | STAFF, WORKLOAD | BOOK | NORMAL | active |
| `catalog:read`, `events:read`, `markets:read`, `prices:read`, `models:read`, `feed:read` | S06, S07, S10, S12, S11, S08 | STAFF, WORKLOAD | BOOK | READ | all |
| `catalog:write` | S06 | STAFF | **TENANT** | SENSITIVE | tenant active |
| `events:write`, `markets:write` | S07, S10 | STAFF | **TENANT** | NORMAL | tenant active or suspended |
| `prices:policy`, `prices:calculate` | S12 | STAFF, WORKLOAD | BOOK | SENSITIVE, NORMAL | draft, active |
| `models:write`, `models:approve` | S11 | STAFF | BOOK | SENSITIVE, CRITICAL | draft, active |
| `feed:map` | S08 | STAFF | BOOK | SENSITIVE | draft, active |
| `odds:push` | S08 | INTEGRATION | BOOK | NORMAL | active |
| `experience:rebuild` | S35 | WORKLOAD | BOOK | | runbook credential only |
| `stream:read`, `ticker:read`, `main-lines:write`, `invalidations:write`, `markets:create` | S35, S14, S10 | WORKLOAD | BOOK | | |

Permissions of Wallet, Ledger, Transactions, Reconciliation and Recovery Control are **not** in the catalog. They
cannot be granted to a person in this spec.

**Events and markets belong to the tenant, not to a book.** The tables of S06, S07 and S10 have no book. Today their controllers authorize one book and then change what all books of the
tenant use: a trader of A1 can cancel a match for A2. With scope `TENANT` that power is named and given on purpose, by the template Event Desk. The alternative is to leave it at `BOOK` and accept
that each trader acts for all books (D012-20). Reading with the scope of a book stays, since this is shared reference data. The commands keep working while a book or the tenant is suspended,
because the end or cancellation of a match must be recorded whatever happens to the business; they publish nothing. Workload callers keep their scopes of today.

### New names in existing services

Today one permission covers both the dangerous and the protective direction. `trading:instruct` prices, suspends, locks and stops rules
(`TradingController.java:96`, `FollowController.java:81,111`), and `board:write` puts on and takes off. That would block protection
exactly in a suspended book.

| New permission | Owner | Covers | Book states |
| --- | --- | --- | --- |
| `trading:protect` | S13 | suspend a market, lock, stop a rule or a family | all but closed |
| `trading:configure` | S13 | line profiles, before opening as well | draft, active |
| `board:withdraw` | S14 | take off the board, suspend an offer | all but closed |
| `models:cover` | S11 | extend an approved model to a new revision of its event, with **unchanged** distribution; one person, `NORMAL` (D012-17) | draft, active |

The gateway asks for the protective name as **required** and the full name as **optional**. The owner looks at the direction of the
command: lifting, unlocking, activating, putting on and closing an offer for good need the full one. Whoever may price may also protect: every template with
`trading:instruct` has `trading:protect`.

### Player permissions

Fixed for a signed-in player, never granted: `experience:read`, `account:self.read`, `account:self.join`, `account:self.update`,
`account:self.protect`, `account:self.close`, `identity:self`. Book states are in [player-account](player-account.md#what-a-player-can-do).

## New staff permissions

`tenancy:*` and `players:*` are listed with their calls in [tenancy-policy](tenancy-policy.md#api-internal) and
[player-account](player-account.md#staff-operations). S02 adds:

| Permission | Scope | Risk | Acts on |
| --- | --- | --- | --- |
| `identity:staff.read`, `identity:audit.read` | TENANT | READ | grants and audit of this tenant only |
| `identity:staff.invite` | TENANT or BOOK | SENSITIVE; CRITICAL when the grants in it are | |
| `identity:grant.write` | scope of the grant | SENSITIVE; CRITICAL for administrator, `ALL_BOOKS`, `OPERATOR_BOOKS`, `TENANT`, **every grant of `PLATFORM` scope** and every permission that counts for two people | |
| `identity:grant.revoke` | scope of the grant | NORMAL; CRITICAL if it leaves the tenant with fewer than two usable administrators | |
| `identity:restriction.write` | BOOK or TENANT | the same | BOOK: trading permissions of any staff member in the books of the giver, also against a wider grant, and the list of those people (name, identifier, trading permissions). TENANT: everything in the tenant |
| `identity:restriction.desk` | TENANT | NORMAL | takes `events:write` and `markets:write` from one staff member in the tenant, and nothing else |
| `identity:restriction.lift` | the same as the restriction | CRITICAL | |
| `identity:grant.confirm` | scope of the grant | SENSITIVE; CRITICAL where the grant was | unconfirmed grants after a factor reset |
| `identity:player.lock`, `identity:player.sessions.end` | BOOK or TENANT | NORMAL | a player who has an account in that book, or in a realm of the tenant |
| `identity:player.unlock`, `identity:player.enable`, `identity:player.factor.reset` | TENANT | CRITICAL | players of the tenant's realms |
| `identity:player.disable` | TENANT | SENSITIVE | the same |
| `identity:staff-subject.lock`, `.disable`, `.sessions.end` | **PLATFORM** | NORMAL, SENSITIVE for disabling; more than three subjects by one person in an hour (proposed) are refused, with an alert | the staff subject in all tenants |
| `identity:staff-subject.unlock`, `.enable`, `.factor.reset` | **PLATFORM** | CRITICAL | the same |
| `identity:role.write`, `identity:role.withdraw` | TENANT | CRITICAL; NORMAL, but CRITICAL for versions with administration or approval | |
| `identity:integration.write`, `identity:integration.revoke` | TENANT | CRITICAL, NORMAL | |
| `identity:change.approve` | scope of the change | SENSITIVE | |
| `identity:recovery.attest` | PLATFORM or TENANT | CRITICAL | |

Unless their contract says otherwise, permissions of `identity:*`, `tenancy:*` and `players:*` work in every state of the book.

Taking authority away is easier than giving it, except where it would leave a tenant without two administrators. A tenant has no power over a staff **subject**, because the same person may
work for another tenant. It has full power over that person's authority **in the tenant**.

## Role templates

Templates are data. A tenant copies one and may remove permissions, or combine permissions that its administrator may delegate.
"Uses" can be exercised; "gives" can only be delegated.

| Template | Scope | Uses | Gives |
| --- | --- | --- | --- |
| Platform Administrator | PLATFORM | `tenancy:tenant.write`, staff-subject permissions, `identity:recovery.attest`, `identity:change.approve` | platform roles; the first administrators of a tenant |
| Platform Auditor | PLATFORM | platform audit and directory reads | |
| Tenant Administrator | TENANT | `tenancy:*` but tenant and directory, `identity:*` of tenant scope, `board:withdraw`, all reads | every staff permission of the tenant |
| Operator Administrator | OPERATOR_BOOKS | `tenancy:book.suspend`, `board:withdraw`, `identity:staff.invite`, `identity:grant.*`, `identity:restriction.write`, `.lift`, `identity:change.approve`; `players:read`, and `restrict`, `release`, `close`, `agent.assign` in class commercial; reads | permissions of BOOK scope for its books |
| Book Administrator | BOOK | the same for one book, brand data | the same for one book |
| **Shift Lead** (added) | BOOK, ALL_BOOKS | all of Trader, `identity:restriction.write`, `tenancy:book.suspend`. A shift lead of all books also gets a second role with `identity:restriction.desk` in tenant scope | |
| Trader | BOOK, ALL_BOOKS | `trading:instruct`, `publish`, `protect`, `configure`, `read`, `ticker`; `board:*`; `models:cover`; reads of catalogue and prices | |
| **Event Desk** (added) | TENANT | `events:write`, `markets:write`, reads. A small company gives it to its traders as a second role | |
| Pricing and Models (added) | BOOK, ALL_BOOKS | `prices:policy`, `models:cover`, `models:write` **or** `models:approve`, reads | |
| Feed Operator (added) | BOOK, ALL_BOOKS | `feed:map`, `feed:read`, reads | |
| Catalogue Editor (added) | TENANT | `catalog:write`, `catalog:read` | |
| Risk Manager | BOOK, ALL_BOOKS | `trading:protect`, `board:withdraw`, reads | |
| Compliance Officer | BOOK, TENANT | `players:read`, `reveal`, `restrict`, `close`; restrict in class compliance; in tenant scope `players:cross-book.read`, `case.open`; `tenancy:policy.*`; audit | |
| Responsible Gaming Officer | BOOK, TENANT | the same player permissions in class protective, without `tenancy:policy.*` | |
| Cashier Operator | BOOK | `players:read` masked | |
| Customer Support | BOOK | `players:read` masked, `players:reveal`, `players:profile.write`, `players:restrict` in class protective, `identity:player.lock`, `identity:player.sessions.end` | |
| Support Supervisor (added) | TENANT | the same, `identity:player.unlock`, `.enable`, `.factor.reset` (two of them for each), `identity:player.disable` | |
| Auditor | BOOK, TENANT | reads and audit | |
| Master Agent, Agent | not grantable | | |
| Player | own account | the fixed list above | |

- Cashier, Compliance, RG and Risk are thin because S26, S04, S05, S18, S19 and S20 are not built.
- The Platform Administrator holds nothing inside a tenant. See [identity](identity.md#delegated-administration).

No permission releases a `COMPLIANCE` or `PROTECTIVE` restriction or ends or declines a protective case
([F012-03](../design-closure.md#f012-03-protective-authority)). A recovery administrator holds only the appointment of
Tenant Administrators ([F012-09](../design-closure.md#f012-09-open-review-findings)).

## Incompatible pairs

| Pair | Reason |
| --- | --- |
| `tenancy:policy.write` and `tenancy:change.approve` in the same scope | author and approver |
| `identity:grant.write` and `identity:change.approve` in the same scope | the same |
| `models:write` and `models:approve` | the same (D012-17) |
| any write permission and an `Auditor` role in the same tenant | independence |

Pairs are checked when a grant is made and when a book changes operator, since that widens `OPERATOR_BOOKS`.

A small tenant may have only two administrators. Both then need request **and** approval. So for the first two
pairs the hard rule is "not the same request" (two different subjects), and "both held by one person"
is a warning that the tenant can harden into a refusal. For models and auditors the pair is refused.

## Two-person actions

Book activation, reactivation, closure, change of operator, jurisdiction, realm or products; policy publication; release
of a domain; administrator grants, `ALL_BOOKS`, `OPERATOR_BOOKS`, tenant grants and grants of what counts for two people; any act that leaves a tenant with fewer than two usable administrators;
roles; lifting a restriction of staff; factor reset;
unlocking or enabling a subject; integration creation, widening and reactivation; release of a commercial player restriction or suspension, closing for a player,
reopening of an account, assignment of an agent; model approval; platform access to a tenant; attestation and reopening after a restore.

Not two-person, on purpose: suspending, locking, restricting, revoking, ending sessions and taking off the board. Urgent protection
must not wait for a second person. The one exception is an act that would leave a tenant with fewer than two administrators: a thief must not be able to become the last one. The emergency stop for a stolen administrator is the lock of the
subject by one person of the **platform**, at any hour. Ordinary price changes are not two-person either.

**Who may be the second person.** Not the author, and not a person who gains by the change: nobody approves a grant to themselves, or a change of
operator that widens their own grants. Who only loses by it may approve, but **does not count as an available approver**: nobody has to wait for a hostile administrator to agree to their own removal.

If S02 finds that a tenant has no other eligible approver, **a platform administrator may approve without a grant in the tenant**. This is the only exception to "platform staff hold nothing in a tenant", and it is a closed list of changes that S02 itself decides and executes:
giving, inviting with, confirming or revoking a **grant**, and placing or lifting a **restriction of staff**. It covers the decision about one request, never making a request, and the tenant sees it in its audit. It never applies at S01, S03 or S11, to players (`players:*`, `identity:player.*`), policies, models, roles or integrations.
There the action waits until the tenant has a second person of its own. So a single protective officer cannot release a player with the help of the platform.

**Fewer than two usable administrators.** Every action above would stop. Platform recovery
([ADR-032](../adr-proposals/ADR-032-identity-recovery.md#loss-of-administrators)) then applies, and not only when the last one is gone. Provisioning
requires two administrators before the first activation.
