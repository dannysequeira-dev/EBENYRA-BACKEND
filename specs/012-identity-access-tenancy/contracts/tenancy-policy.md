# S01 tenancy-policy — proposed contract

Owner of tenant, operator, book, brand, jurisdiction binding, policies, product availability and domains. It holds no
grant, no identity and no money.

## Conceptual model

```mermaid
erDiagram
  TENANT ||--o{ OPERATOR : has
  TENANT ||--o{ BOOK : has
  TENANT ||--o{ CAPITAL_POOL : registers
  TENANT ||--o{ REALM_REFERENCE : uses
  BOOK ||--o{ OPERATOR_ASSIGNMENT : "operated by, over time"
  OPERATOR ||--o{ OPERATOR_ASSIGNMENT : operates
  BOOK ||--o{ BRAND : "sold as"
  BOOK ||--o{ JURISDICTION_BINDING : "bound to, over time"
  BOOK ||--o{ CAPITAL_POOL_REFERENCE : "refers to"
  CAPITAL_POOL ||--o{ CAPITAL_POOL_REFERENCE : "is referred by"
  BOOK ||--o{ PRODUCT_AVAILABILITY : offers
  BRAND ||--o{ DOMAIN_BINDING : "reached at"
  POLICY_BUNDLE ||--|{ POLICY_VERSION : has
  POLICY_VERSION ||--o{ POLICY_VALUE : states
  CHANGE_REQUEST ||--o{ CHANGE_DECISION : "decided by"
```

`CAPITAL_POOL` is an identifier, a tenant and a name (D012-12). It has no amount, currency or link to a wallet, and no
service reads it.

## Consistency boundaries

| Aggregate | Holds | Protects |
| --- | --- | --- |
| Tenant | state, version | identity and lifecycle |
| Operator | tenant, state | belongs to one tenant |
| Book | tenant, state, realm, operator assignments, jurisdiction bindings, product availability, scope rollout | activation conditions |
| Brand | book, metadata, state | belongs to one book |
| DomainBinding | host, target, proof, state | one live target for a host |
| PolicyBundle | versions of one kind at one level | immutability, order in time |
| ChangeRequest | digest of the exact change, author, decision | two people |

| Invariant | Local transaction and protection |
| --- | --- |
| A book, operator, brand or pool never changes tenant | Composite foreign keys `(tenant_id, id)`; the parent column cannot be updated |
| A book has at most one operator at a time | Exclusion constraint on book and period; the change locks the book row |
| Activation meets every condition | Locks in the order below, conditions read under them, conditional update on version, fact and audit written with it. What S02 said about the requester was fetched before and its age is checked inside |
| Versions of a bundle at one level never overlap | Lock of the bundle row; exclusion constraint on the period |
| A submitted version never changes | No update grant on its content columns, and a trigger that refuses it |
| Author and approver differ | Domain rule and `CHECK (approved_by IS DISTINCT FROM requested_by)`; the approval names the digest |
| A host has one live binding | Partial unique index on the normalized host for live states |
| Realm of a book is fixed once an account may exist | Changing it is refused after the first activation |

**Lock order**, for every command: ChangeRequest, Tenant, Operator, policy bundles by level and identifier, Book, Brand, DomainBinding, head of the directory.
Rows that a command only reads for a condition are locked for share, those that it changes for update. Activation takes tenant, operator, bundles for share and the
book for update, so that a suspension or a publication cannot slip in between. Which operator and bundles matter is known only from the book: after the book is locked they are
read again, and the command starts over if they changed. The row of a bundle, at every level from platform to brand, is inserted if missing (`ON CONFLICT DO NOTHING`) before it is locked, by the publishing and by the activating command, so that a first version has something to lock. Such an insert takes a weak key lock on its parent before the parent's turn; the book is therefore locked with `FOR NO KEY UPDATE`, which does not conflict with it. The resolved values for the directory are
computed after its head is locked, so that two publications cannot each miss the other.

The period constraints need a range type with an equality column. In PostgreSQL this normally uses the extension
`btree_gist`. Whether the approved image and the owner role may create it is checked in C1; without it the lock of the
parent row and a check in the same transaction carry the rule.

Indexes that need a reason: directory feed by position; books by tenant; bindings by host; versions by bundle and start.

## States

```mermaid
stateDiagram-v2
  state "Book" as B {
    [*] --> DRAFT
    DRAFT --> ACTIVE : activate, two people, conditions met
    ACTIVE --> SUSPENDED : suspend, one person
    SUSPENDED --> ACTIVE : reactivate, two people, conditions met again
    ACTIVE --> CLOSING : close, two people
    SUSPENDED --> CLOSING : close, two people
    CLOSING --> CLOSED : obligations confirmed by their owners
    DRAFT --> CLOSED : discard
  }
```

- Tenant: `PROVISIONING`, `ACTIVE`, `SUSPENDED`, `CLOSED`. A suspended tenant makes every book unusable without
  changing the state of any book, so lifting it restores exactly what was there.
- Operator and brand: `ACTIVE`, `SUSPENDED`, `CLOSED`. A suspended operator makes the books that it operates unusable.
- Domain: `PENDING_PROOF`, `VERIFIED`, `FAILING`, `RELEASED`. Only `VERIFIED` resolves. Leaving `VERIFIED` ends every session that was opened at that
  host, because whoever holds the domain now receives its cookies. A released host cannot be bound by another tenant for a cooling period
  (30 days, proposed).
- Policy version: `DRAFT`, `SUBMITTED`, `APPROVED`, `EFFECTIVE`, `SUPERSEDED`, or `REJECTED`, `WITHDRAWN`.
- `CLOSING` to `CLOSED` cannot happen in this spec: no owner of obligations gives the confirmation yet.

Usable state of a book = the strictest of tenant, operator and book. Effects by state are properties of each
permission ([catalog](permissions.md)): in `SUSPENDED`, reads, status queries, protective actions and administration
work; new commercial activity does not.

## Activation conditions

1. Tenant active and an active operator assigned.
2. Player realm assigned.
3. A jurisdiction binding in force.
4. Effective policy resolves with no missing mandatory key.
5. At least one product declared available. Availability says that a product may be offered, not that it is lawful.
6. Two usable administrators in the tenant, as answered by S02 with the question about the requester. In C1 a stub in tests answers; C3 proves it again with S02, and no deployed book leaves `DRAFT` before that.
7. Scope rollout confirmed (from C5 on with the takedown credential of S14, if D012-22 is approved): for each workload that serves books, an operator states the configuration revision that
   includes the book, and S01 records who said so. It is an attestation. S01 cannot verify the configuration of
   others, and the [runbook](../plan.md#runbooks) includes a probe for each service.

Scopes of workloads are read at start, so the rollout restarts the trading services of every book. It needs a quiet window, and several books should be
added at once. Before activation, in `DRAFT`, a book can already have events, markets, policies, models, line profiles and calculated prices, but nothing can be
published in it.

## Policy resolution

Combination operators and publication history are those of [F012-04 and F012-05](../design-closure.md#f012-04-policy-history); they
replace the three rules below and the period constraint on versions.

Levels, from general to specific: `PLATFORM`, `JURISDICTION`, `TENANT`, `OPERATOR`, `BOOK`, `BRAND`. Each key of the
key registry declares one combination rule and whether it is mandatory.

| Rule | Meaning | For |
| --- | --- | --- |
| `STRICTEST` | The strictest value of all levels. A lower level can only narrow. An attempt to widen is refused at submission and again at resolution | Authentication, protective and jurisdiction keys |
| `NEAREST` | The value of the most specific level | Presentation, locale, optional features |
| `FIXED` | Only the platform or the jurisdiction may set it | Keys that may never be delegated |

- Resolution is a pure function of the versions in force at an instant. The result lists for each key the value, the
  level and the version that it came from, and has a digest. The digest is the `policyVersion` used elsewhere.
- No value for a mandatory key: `UNRESOLVED` with the names of the missing keys. No default is invented.
- A policy that starts in the past is refused. Correction means a new version from now on.
- History: versions are never deleted, so the policy at any instant can be resolved again.
- Accepted commercial terms are never recalculated from a later policy.

Initial keys, without values: allowed sign-in methods, player MFA requirement, session limits, step-up rules, public
browsing, product availability, KYC level reference, protection policy reference, brand presentation. Their values
come from authorized people. Synthetic values in tests are labelled as synthetic.

## Two people

`ChangeRequest` holds the canonical content of a change and its digest. An approver sees that content and approves
that digest. At execution S01 checks again that the content still applies (expected versions) and that both people
are authorized now: the approver by context, the requester by a [question to S02](delegated-context.md#two-person-changes).
A change of operator also asks S02 which grants of scope `OPERATOR_BOOKS` it would widen or narrow, and is refused if an incompatible pair would arise. The approver sees that list, and neither person may gain by it. Requests expire after seven days (proposed). Actions that need it are in
[permissions](permissions.md#two-person-actions).

## Domain proof

The tenant publishes a random challenge in DNS under its host. S01 checks it through a port with bounded lookups. It
opens no address supplied by a tenant. Names are normalized to ASCII form; wildcards, addresses, single labels,
platform names and public suffixes are refused. Proof is repeated every hour (proposed), and a change of name servers raises an alert. A wrong or missing record in an
authoritative answer, confirmed by a second resolver, moves the domain to `FAILING` at once. If there is **no answer for this domain** while the control domains of the platform answer, it is asked again within the hour and then becomes `FAILING`:
whoever controls the DNS could keep silent on purpose. Only if the control domains fail as well is it a fault on our side: then the states stay for at most 6 hours (proposed) with an alert, and
no new binding is made. Otherwise one resolver fault would sign out the players of every brand. The sandbox uses a
synthetic resolver.

## API (internal)

| Call | Permission | Scope | Two people |
| --- | --- | --- | --- |
| `POST /tenants`, `POST /tenants/{id}/state` | `tenancy:tenant.write` | PLATFORM | reactivation |
| `POST /operators`, `POST /books`, `POST /books/{id}/brands` | `tenancy:org.write` | TENANT (brand: BOOK) | no |
| `POST /books/{id}/operator` | `tenancy:org.write` | TENANT | yes, it moves grants of scope `OPERATOR_BOOKS` |
| `POST /books/{id}/jurisdiction`, `/products`, `/realm` | `tenancy:book.configure` | BOOK | yes |
| `POST /books/{id}/scope-rollouts` (configuration revision, services probed) | `tenancy:book.rollout` | BOOK | no, recorded by name |
| `POST /books/{id}/activation`, `/closure` | `tenancy:book.activate` | BOOK | yes |
| `POST /books/{id}/suspension` | `tenancy:book.suspend` | BOOK | no |
| `POST /domains`, `POST /domains/{id}/proof`, `/release` | `tenancy:domain.write` | TENANT | release |
| `POST /policies/{bundle}/versions` and `/submission`, `/withdrawal` | `tenancy:policy.write` | level of the bundle | no |
| `POST /changes/{id}/decision` | `tenancy:change.approve` | scope of the change | is the second person |
| `GET /policies/effective?at=` | `tenancy:policy.read` | BOOK | |
| `GET /directory?after=` , `GET /directory/books/{id}`, `GET /directory/chain?number=` | `tenancy:directory.read` | workload only | |
| `GET /subject-security` (latest known state of staff subjects, for a recovery of S02) | `tenancy:subject-security.read` | workload S02 only | |

Paths are below `/internal/v1/tenancy`. Refusals include `BOOK_NOT_READY` with the unmet conditions,
`POLICY_UNRESOLVED`, `POLICY_WIDENS_PROTECTION`, `EFFECTIVE_TIME_IN_PAST`, `SAME_PRINCIPAL`, `CONTENT_CHANGED`,
`STALE_VERSION`, `DOMAIN_IN_USE` and `REALM_FIXED`.

## Directory

The feed is the chained change log of [F012-06](../design-closure.md#f012-06-directory-and-chain), which replaces the
record-by-position feed described here.

`GET /directory?after=<position>` returns the current record of each tenant, book, operator assignment, realm
reference and domain changed since a position, with `position`, `securityEpoch` and the time of the answer (for display; the reader measures age by its own clock). The record of a book includes the resolved
values of the keys that S02 needs (sign-in methods, MFA, session limits, step-up, public browsing), their digest, and **every** approved future version of them with its start. S02 can so switch at the right second without another question. The answer also has the
number and chained digest of the last change, for the detection of an undeclared restore ([ADR-032](../adr-proposals/ADR-032-identity-recovery.md)). It is
state and not history, so a reader that lost its place reads from the start. Positions become visible in commit
order: a writer takes the lock of the directory head before it takes its position. Changes of an organization are rare
enough for that lock.
