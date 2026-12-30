# Spec 012 — Functional specification

Status: approved ([owner mandate](owner-mandate.md)); [design closure](design-closure.md) holds where it differs. Normative together with [scope](scope.md) and [contracts](contracts/README.md). Identifiers map to
[tasks](tasks.md) and to the [acceptance matrix](acceptance-matrix.md). "Must" states a requirement, not something that
exists.

## Terms

| Term | Meaning here |
| --- | --- |
| Tenant | The customer of the platform and the outer isolation boundary |
| Operator | The party responsible for operating books, within one tenant |
| Book | The commercial and accounting scope. Accounts, prices and money belong to a book |
| Brand | A commercial face of one book: name, appearance, domains |
| Capital pool | A reference to a financial resource. It is no wallet and no book, and has no effect in this spec |
| Realm | The set within which an identity is unique and can sign in |
| Subject | One identity in one realm. It carries no commercial fact |
| Player account | The commercial relationship of one subject with one book |
| Grant | A role version given to a staff or integration principal in an access scope |
| Delegated context | A short-lived statement signed by S02: this person, these permissions, this scope, for this service, presented by this workload |
| Originator | The person or integration behind a request, kept apart from the workload that sends it |

## User journeys

1. **A tenant starts.** A platform administrator provisions tenant A and invites its administrator. That person enrols
   MFA, creates operator, book A1 and two brands, binds the jurisdiction and submits policies. A second person approves.
   A1 becomes active only when every condition is met.
2. **A trader works in several books.** Trader X holds "all books of tenant A" and trades in A1 and A2 from one session,
   naming the book in each command. Book A3 is provisioned; X can work in it as soon as it is active. Trader Y trades in
   A1, reads A2 and cannot see A3. Neither reaches tenant B.
3. **A player has several accounts.** Player Z signs in at book A, then joins book B and book C explicitly and holds
   three accounts with different identifiers and states. B suspends its account; A and C are unaffected.
4. **An identity is stolen.** Support of one book locks the identity. The thief, who also holds the mailbox, cannot undo that. Every session in every book ends within the stated
   limit, live connections included. The commercial states of the three accounts do not change.
5. **A trader is dismissed at night.** The shift lead restricts the person in the books of the shift, alone, and for events and markets if they hold that narrow permission. The answer lists what the person can still do and whom to call. The next command in those books is refused within the
   stated limit and the automatic rules that the trader is responsible for stop publishing. The shift sees which rules need someone and takes them over. An administrator revokes the
   grants in the morning.
6. **A database is restored.** S02 starts closed. Old sessions do not work, staff grants wait for re-attestation, and
   nothing reopens by itself.

## Organization and policy (S01)

| ID | Requirement |
| --- | --- |
| TEN-01 | Tenant, operator, book, brand, jurisdiction binding, capital pool reference, policy bundle and version, product availability and domain binding are separate records with immutable identifiers and explicit parents. A book never changes tenant. |
| TEN-02 | A tenant owns many operators and books; a book has one responsible operator at a time, with history, and many brands; a brand belongs to one book. |
| TEN-03 | States and transitions are those of the [contract](contracts/tenancy-policy.md#states). A new book is not operational. |
| TEN-04 | A book is activated only when it has an operator, a player realm, a jurisdiction binding, every mandatory policy resolved, two usable administrators in the tenant, and confirmation that the workload scopes include it. The conditions are checked in the activating transaction. |
| TEN-05 | Suspension takes one authorized person and is immediate at S01. Reactivation takes two. |
| TEN-06 | A policy version is immutable once submitted. Publication needs an approver other than the author, takes effect at a stated time that is not in the past, and never overlaps another version of the same bundle and level. |
| TEN-07 | Effective policy is resolved by the typed operator of each key ([F012-05](design-closure.md#f012-05-combination-operators)). No universal numeric comparison. |
| TEN-08 | A mandatory key without a value makes the policy `UNRESOLVED`, and what depends on it is refused. |
| TEN-09 | The policy in force at any past time can be reconstructed with its versions, authors, approvers and reasons. |
| TEN-10 | A custom domain is bound only after proof of control, belongs to one brand (or to one tenant portal) at a time, and is checked again periodically. A failed check ends its sessions and allows no new sign-in. |
| TEN-11 | S01 publishes an authenticated directory of tenants, books, states, realms and domains with a version and a position, for S02 and the gateway. |
| TEN-12 | S01 invents no commercial, financial or regulatory rule. It stores keys, values and sources that an authorized person supplies. |

## Identity and authentication (S02)

| ID | Requirement |
| --- | --- |
| IDN-01 | A subject belongs to one realm of one audience, `PLAYER` or `STAFF`. A person who is both has two subjects that the system does not link. |
| IDN-02 | Subjects are never linked or merged because of an equal email, name, telephone number or provider account. |
| IDN-03 | S02 stores no account, balance, wager, limit, eligibility, risk or KYC fact. |
| AUT-01 | A player can register and sign in locally where the authentication policy of the book allows it. Staff cannot register: they are invited. |
| AUT-02 | Registration, sign-in and recovery answer the same, in content and in comparable time, whether the identity exists or not. |
| AUT-03 | Passwords are stored with Argon2id, with parameters recorded for each hash and upgraded at sign-in. Hashing capacity is bounded. |
| AUT-04 | Attempts are limited by subject, by source and in total, with growing delays. A limit cannot be used to lock a person out for good. |
| AUT-05 | An email is verified before it can recover an identity. Verification and recovery tokens are single use, short-lived and stored as digests. |
| AUT-06 | Recovery ends every session of the subject, and by itself never satisfies MFA. |
| AUT-07 | Google sign-in uses Authorization Code with PKCE, `state` and `nonce`, exact issuer, audience, signature, expiry and callback. The external key is issuer plus subject. |
| AUT-08 | A repeated or concurrent callback has one effect. An interrupted registration can be resumed or expires, and leaves no partial identity. |
| AUT-09 | Linking needs a live session with recent reauthentication and a fresh provider sign-in. If the provider account belongs to another subject, it is refused. |
| AUT-10 | The last method by which a subject can sign in and recover cannot be removed, also under concurrent removals. |
| AUT-11 | A provider outage affects sign-in through that provider only. It creates no identity and bypasses nothing. |
| AUT-12 | Staff always use MFA, passkey preferred, TOTP accepted. No staff permission is usable without it. Player MFA is optional unless policy requires it. |
| AUT-13 | Sensitive operations need a stated assurance level reached recently (step-up). |
| AUT-14 | TOTP steps, recovery codes and WebAuthn challenges are accepted once. |
| AUT-15 | A security lock is lifted only by a governed act of two people. Recovery by the person changes nothing on a locked or disabled subject. |
| AUT-16 | A subject with a second factor always uses it. Changing a method, factor, email or link needs the highest level that the subject has enrolled, and is notified to the person. |
| AUT-17 | No password, link or session that was set before the email was verified survives the activation. |
| SES-01 | A browser holds one opaque session handle in a host-bound cookie. The handle changes at sign-in and step-up. Players and staff use different hosts and cookies. |
| SES-02 | Sessions end by idle time, absolute time, sign-out, global sign-out, lock, credential change and recovery. |
| SES-03 | A person can list and end the sessions of their own identity. |
| SES-04 | For an approved native client, refresh tokens are opaque, rotated on each use, grouped in families, and a family is revoked when a used token returns. Slice C2b. |
| SES-05 | S02 stores only digests of handles, tickets and tokens. |
| SES-06 | A player session works only at the domain where it was opened, and ends when that domain is no longer verified. |
| SES-07 | Background requests do not extend idle time. Staff are warned before the end and can renew in place. |

## Authorization

| ID | Requirement |
| --- | --- |
| AZ-01 | Permissions come from a versioned catalog that names owner, audience, scope kind, risk class and the book states in which each is usable. An unknown permission is denied. |
| AZ-02 | Roles are versioned compositions of catalog permissions and never code constants. A new role version does not change existing grants. |
| AZ-03 | A grant names principal, role version, access scope, validity, author, approver and reason. |
| AZ-04 | Access scopes are `PLATFORM`, `TENANT`, `ALL_BOOKS` of a tenant, `OPERATOR_BOOKS` and `BOOK`. The dynamic ones are evaluated and never expanded into rows. |
| AZ-05 | Evaluation follows the [stated order](contracts/identity.md#evaluation), denies by default and gives the same answer for the same inputs. |
| AZ-06 | Grants only add. A separate restriction can only remove and always wins. |
| AZ-07 | An administrator can grant only permissions that they hold as delegable, inside their own scope, and not beyond their own validity. The one exception is the appointment of regular administrators during a tenant recovery. Nobody changes their own grants. |
| AZ-08 | The actions marked for two people need two different subjects, both authorized at the time of execution. The approval is bound to the exact content. Nobody approves a change that widens their own authority. Giving a permission that counts for such an action takes two people itself. |
| AZ-09 | No role holds a permission pair that the catalog declares incompatible, also when the two come from different grants in overlapping scopes. |
| AZ-10 | A tenant always keeps one usable administrator, except after a security lock, a factor reset or platform recovery. Concurrent removals cannot break this. An act that leaves fewer than two needs a second person. With fewer than two, or with a hostile last one, platform recovery applies. |
| AZ-11 | Every decision about a mutation can be explained later: who, what, where, which grant and policy versions, and why. |
| AZ-12 | No permission exists that skips a rule of Wallet, Ledger, Transactions, recovery, compliance or responsible gaming. |
| AZ-13 | After a revocation commits, no owner admits a new operation under it beyond the limits of [ADR-010, part](adr-proposals/ADR-010-authorization-freshness.md). An operation already admitted completes and is attributed. |
| AZ-14 | Standing authority, such as a follow rule or a derivative family, is checked again each time it is used, against the present authority of the person responsible for it, the state of that subject and of the book. After a denial a person with authority has to take it over. A missing or uncertain answer only pauses it. Taking over changes neither content, version, history nor author. |
| AZ-15 | One staff subject may work for several tenants. A tenant can end that person's authority in the tenant, at once and by one person (two if fewer than two administrators would remain), and can do nothing to the subject or to authority elsewhere, nor learn of it. |
| AZ-16 | Suspending, locking, stopping a rule and taking off the board have their own permissions, need one person, and work in a suspended book. Taking off the board stays possible when S01 or S02 does not answer. |

## Player accounts (S03)

| ID | Requirement |
| --- | --- |
| PA-01 | An account is unique by `(tenant_id, book_id, identity_subject_id)`, closed accounts included, and has its own immutable identifier and a commercial number unique in the book. |
| PA-02 | Joining a book is an explicit command of the player or an accepted invitation. Signing in creates no account. Another brand of the same book leads to the same account. |
| PA-03 | Opening is idempotent. Concurrent requests give one account. |
| PA-04 | Accounts have their own [states](contracts/player-account.md#states). A change of one account changes no other, unless an authoritative protective decision names several. |
| PA-05 | An identity lock changes no account, and an account suspension ends no identity session. |
| PA-06 | A closed account keeps its history, obligations and restrictions. Only staff reopen it, with two people. Joining again does not. |
| PA-07 | S03 holds references to wallet, wagers, limits, risk, line profile, promotions and agent, and none of their values. |
| PA-08 | Staff search is by book, bounded, by permitted fields, with masked contact data, and each reveal is audited. |
| PA-09 | Restricting takes one authorized person with a reason. Lifting a `COMMERCIAL` restriction takes two who hold that class. `COMPLIANCE` and `PROTECTIVE` restrictions cannot be lifted by anybody until S04 and S05 own that decision (F012-03). |
| PA-10 | S03 answers eligibility as `PERMITTED`, `DENIED`, `EXPIRED`, `UNKNOWN` or `UNAVAILABLE` for each required authority. Only `PERMITTED` from all allows, and until S04 and S05 exist the answer is never `PERMITTED`. |
| PA-11 | Opening an account in another book does not avoid a protection. Protective contracts are asked by subject as well as by account. After a self-protection new accounts of the identity open restricted until an officer opens a case or two officers decline it. |
| PA-12 | An agent assignment is an effective-dated reference. No hierarchy is derived from a commercial number. |
| PA-13 | What a player can do is defined for each state of the book. Reading the own account, protecting oneself and asking to close stay possible until the book is closed. |
| PA-14 | A protective case covers the accounts of one identity in its realm, with a separate command and result for each, and restricts new ones while it is open. |

## Integrations and workloads

| ID | Requirement |
| --- | --- |
| INT-01 | Each integration has its own principal, credentials, owner, tenant, books, products and permissions. No credential is shared. |
| INT-02 | S02 generates secrets, shows them once and stores a digest. Lists and logs show only a non-secret identifier. |
| INT-03 | Rotation allows two credentials for a limited overlap. Revocation, suspension and expiry take effect within the stated limit. |
| INT-04 | Creating, widening and reactivating an integration takes two people. Revoking takes one. |
| WL-01 | Workload credentials stay separate from human and integration credentials, and each caller has a different credential for each service that it calls. |
| WL-02 | A delegated context is accepted only from the workload that it names, by the service that it names, for the permissions and scope that it names. |
| WL-03 | A workload that calls for a person never gains more than the lesser of its own ceiling and the context. |
| WL-04 | A service that continues work later acts with its own authority and passes the originator as attribution, never as authority. |
| WL-05 | A service accepts either the old credential or the new one for a caller, by configuration. It never falls back from one to the other. |
| WL-06 | Financial and recovery services keep their authentication unchanged and do not receive a delegated context. |

## Gateways and realtime

| ID | Requirement |
| --- | --- |
| GW-01 | The gateway forwards a closed list of routes. Each states audience, required and optional permissions, scope source, book states, limits and deadline. |
| GW-02 | A player request takes its tenant and book from the verified domain. A staff request names its scope in a header. Both are checked by S02. A body that names another scope is refused by the owner. |
| GW-03 | The gateway removes identity, scope and forwarding headers that a client sends. |
| GW-04 | Changes from a browser need the session cookie, an exact `Origin` and a custom header. |
| GW-05 | Limits exist per source before authentication, and per principal and per book after it. One tenant cannot use up the places of another. |
| GW-06 | Without S02 the gateway denies. It extends no session and no context. |
| GW-07 | Anonymous browsing works only for books whose policy allows it, on routes marked public, and reaches no account resource. |
| RT-01 | A connection ticket is single use, valid 30 seconds, bound to the session, audience, tenant, books and origin group. |
| RT-02 | One staff connection may follow several books of one tenant. Each subscription names one book and is authorized by itself. |
| RT-03 | A player connection reaches the resources of one account in one book. |
| RT-04 | Loss of the session closes the connection; loss of one book ends its subscriptions only. Both happen within the stated limit. |
| RT-05 | If authority cannot be confirmed within the limit, data stops. Reconnecting needs a new ticket and a new snapshot. |
| RT-06 | No command is accepted over a connection. |
| RT-07 | S35 remains a projection service. It asks S02 and decides no identity matter. |

## Recovery, audit and operation

| ID | Requirement |
| --- | --- |
| REC-01 | Each of the three databases has its own roles, migrations, backup and restore, tested by a new write after the restore. |
| REC-02 | A service whose stored security epoch is below the configured floor starts closed. |
| REC-03 | After a declared restore no earlier session, ticket, token or challenge works, no staff grant counts until two people attest it, and every book and account stays closed until two people release it. What was lost with the restore is not known, and the release says so. |
| REC-04 | References between S01, S02 and S03 are reconciled before reopening. What does not match stays closed. |
| REC-05 | An undeclared restore is detected in the cases that ADR-032 lists, and the others are documented. A detection stays until a declared recovery. |
| REC-06 | Nobody who can only change the configuration can start the bootstrap or become administrator alone. Full control of the host is outside this rule (R-13). |
| AUD-01 | Security events are append-only with actor, kind, scope, target, operation, outcome, reason code, versions, correlation and time. |
| AUD-02 | No secret, token, hash, code or key is logged, published or returned after its first disclosure. |
| AUD-03 | Metrics carry no person, email, address or free text as a label. |
| OPS-01 | Each new deployable has a Dockerfile, health, limits, dashboards, alerts and a runbook, and is registered in every gate. |
| OPS-02 | Every endpoint bounds the size of its request and answer, unauthenticated ones first (RB-15 for the three new services and both gateways). |

## Facts and guards

Synchronous, authoritative: evaluation at S02, the directory lookup of an unknown book, eligibility, standing
authority. Durable facts: the [event list](contracts/events.md). Facts are written with the change and read by HTTP; no
broker is used, and no critical decision rests on a fact alone.

## Not decided here

Commercial policies, retention periods, jurisdictions, KYC and protection rules, prices of service levels and any
capacity target. Each needs its owner.
