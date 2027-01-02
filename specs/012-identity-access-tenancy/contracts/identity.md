# S02 identity — proposed contract

Owner of realms, subjects, credentials, sessions, roles, grants and machine principals, and the only signer of
delegated contexts. It knows no account, balance or eligibility.

## Conceptual model

```mermaid
erDiagram
  REALM ||--o{ SUBJECT : contains
  SUBJECT ||--o{ LOGIN_NAME : "signs in as"
  SUBJECT ||--o| PASSWORD : has
  SUBJECT ||--o{ EXTERNAL_IDENTITY : "is known at"
  SUBJECT ||--o{ PASSKEY : has
  SUBJECT ||--o| TOTP_FACTOR : has
  SUBJECT ||--o{ RECOVERY_CODE : has
  SUBJECT ||--o{ SESSION : opens
  SESSION ||--o| REFRESH_FAMILY : "native clients only"
  REFRESH_FAMILY ||--|{ REFRESH_TOKEN : rotates
  SUBJECT ||--o{ ONE_TIME_TOKEN : "is sent"
  ROLE ||--|{ ROLE_VERSION : has
  ROLE_VERSION ||--|{ ROLE_PERMISSION : lists
  PERMISSION ||--o{ ROLE_PERMISSION : "is listed"
  SUBJECT ||--o{ GRANT : receives
  ROLE_VERSION ||--o{ GRANT : "is granted"
  SUBJECT ||--o{ RESTRICTION : "is limited by"
  INTEGRATION ||--|{ INTEGRATION_CREDENTIAL : presents
  INTEGRATION ||--o{ GRANT : receives
```

Not every concept is an aggregate. Boundaries:

| Aggregate | Holds | Why together |
| --- | --- | --- |
| Subject | state, login names, password, external identities, factors, recovery codes | "One usable method must remain" spans all of them |
| Session | handle digest, assurance, times, client; its refresh family if any | Ends as one |
| Role | immutable versions | Published as a whole |
| TenantAccess | the head row of a tenant (and one for the platform), its grants and restrictions | "One administrator must remain" and delegation limits |
| Integration | state, credentials | Rotation overlap |
| OneTimeToken | purpose, digest, subject, expiry | Consumed alone |

A workload principal is a registered name with its allowed targets. Its credential stays in deployment configuration
([integration-workload](integration-workload.md)); S02 does not issue it in this spec.

## Invariants

| Invariant | Protection |
| --- | --- |
| A login name is unique in a realm | Unique `(realm_id, kind, normalized_value)` over verified names; an unverified name reserves nothing |
| An external identity has one subject in a realm | Unique `(realm_id, issuer, external_subject)`. Never by email |
| One usable and recoverable method remains | Lock the subject row for any change of method, count what would remain, then write |
| One-time things are used once | `UPDATE ... SET consumed_at ... WHERE digest = ? AND consumed_at IS NULL AND expires_at > ? RETURNING`, in the transaction of its effect |
| A TOTP step is used once | Conditional update of the last accepted step |
| One winner in a rotation | Lock the session row, consume and issue in one transaction |
| One usable administrator remains | Lock the TenantAccess row for every command that can remove one, listed below |
| Nobody grants beyond their own | The grants of the giver are read under the same lock |
| Two people | `CHECK` on the two subjects; both are evaluated at execution |

Lock order: TenantAccess (platform first, then by identifier), Subject, Session. A command on a staff subject reads the tenants
where it holds grants, takes those rows in order, then the subject, and reads the list again. If a tenant was added
meanwhile, it starts over.

A **usable administrator** is an `ACTIVE` subject with MFA and an administrator grant, that is, one with usable `identity:grant.write` and `identity:change.approve` in tenant scope, whatever its role is called. The grant has no end, is confirmed, and is not under a restriction for the whole tenant.
A restriction for single books does not count. Revoking or restricting such a grant, withdrawing its role version, disabling the subject and removing its last factor are refused if nobody would remain, and
**need a second person if fewer than two would remain**. Otherwise one stolen administrator could remove the others one by one and then be protected as the last. A security lock and a
factor reset are **not** refused, since protection comes first; they raise an alert, and platform recovery follows, which may also remove a hostile last administrator. Grants with an end
never count, so expiry cannot break the rule.

**Failures that must be remembered.** `UnitOfWork` rolls back when an exception leaves it. A failed attempt, a refresh
reuse and a refused step-up must be **committed first** and refused after. Each has a test that reads the database
after the refusal.

## Subject states

```mermaid
stateDiagram-v2
  [*] --> PENDING : register or invite
  PENDING --> ACTIVE : verified, method set (staff: MFA enrolled)
  PENDING --> EXPIRED : not completed in time
  ACTIVE --> LOCKED : security lock
  LOCKED --> ACTIVE : governed unlock only, two people
  ACTIVE --> DISABLED : administrative
  LOCKED --> DISABLED : administrative
  DISABLED --> ACTIVE : two people
  ACTIVE --> RECOVERY_HOLD : security epoch raised
  RECOVERY_HOLD --> ACTIVE : method reset, staff re-attested
```

Throttling is not a state. It is a delay on attempts and does not end sessions. `EXPIRED` frees the login name.

**A lock is not undone by the person.** Whoever stole an identity often holds the mailbox too. Recovery of a `LOCKED` or `DISABLED` subject gives the usual
answer and changes nothing. The governed unlock replaces the recovery address and the methods that may be known to others. The same holds in
`RECOVERY_HOLD` if something later is known elsewhere. S03 keeps for players, and S01 for staff, the latest `SubjectLocked`, `SubjectUnlocked`, `SubjectDisabled` and `CredentialChanged` of each subject: identifier, kind, position and time, no
secret, read every 10 s (proposed) from the facts of S02. In closed mode S02 imports them (`subject-security` at S01 and S03) before any recovery opens. A subject for whom a peer knows **any** of these after the restored position can be recovered by
governed support only: an unlock may have replaced a stolen mailbox that the backup brings back.

**Who may lock whom.** The realm of a player belongs to one tenant, so staff of that tenant may lock a player, also support of a book where the
player has an account. S02 asks S03 whether there is one; without an answer only a holder of tenant scope can lock. The lock works in all books of the realm; the screen says that without naming
the books. Locks are limited for each person and hour, and more raise an alert, since each unlock costs two people. Beyond the limit support can still end sessions, and a holder of tenant scope can go on locking. If the lock was a mistake, those two can lift it and leave the methods as they are. A locked
player can still be protected or closed through support. A staff subject may work for several tenants. Only platform
staff lock, unlock, enable, reset or sign out the **subject**. A tenant takes away the person's authority **in the tenant**, at once and by one person, with a restriction or
by revoking.

## Authentication

Methods: password; Google; passkey; TOTP as a second factor; recovery code.

| Level | Reached by | Used for |
| --- | --- | --- |
| `L1` | Password, or Google alone | Player self-service that is not sensitive |
| `L2` | Two factors: password with TOTP or a recovery code; Google with TOTP | Staff minimum |
| `L3` | A passkey with user verification | Preferred for staff; may be required for `CRITICAL` actions |

Google is one factor. Its claims about MFA are not used. A recovery code gives `L2` for enrolling a factor and
for nothing else. These levels are internal names and claim no equivalence with a published assurance standard
(gap VG-1).

- **No downgrade.** A subject that has enrolled a second factor always needs it to sign in and to authenticate again. `L1` exists only for those
  who have none.
- **Changing a method**, a factor, the email or a link needs a recent authentication at the highest level that the subject has enrolled. Removing the last factor needs
  that factor, or governed recovery.
- Each such change sends a notice to the former and the new address.
- `CRITICAL` staff actions should need `L3`, because a passkey cannot be relayed by a false page or a compromised gateway (D012-20).

### Registration and recovery

- **Nothing set before verification counts.** Registration takes an email and no password. The password is set in the browser that opens the verification link. Activation removes every
  method, link and session that existed before (except the provider sign-in by which a person is registering in this same browser). Otherwise an attacker could register the address of a victim, and the victim would confirm the attacker's password.
- The answer to a request to register, verify or recover is always "if this is possible, a message was sent". Work of
  comparable cost is done when the name is unknown, including one password hash.
- If the name exists, the message says so to its owner and names only the realm that the person is using.
- Recovery token: 256 random bits, 15 minutes, single use, digest stored, bound to the subject and to the version of
  its credentials, so that any change makes it void.
- After recovery every session ends. A subject with MFA must still present a second factor or a recovery code.
- Staff who lost every factor are recovered by two **platform** administrators, who verify the person outside the system. Nobody sees or sets a credential. The
  new enrolment needs a single-use code that is handed over outside the mailbox, because the mailbox may belong to one of the employers. Every grant of the
  person is then unconfirmed until its tenant confirms it (`identity:grant.confirm`), after contact with the person outside the platform. A grant that needed two people needs two again, others one. Platform grants are confirmed by two
platform administrators who did not do the reset. If a tenant has too few people for this, platform recovery applies.

### Invitation of staff

`INVITED` token of 72 hours, single use, bound to realm, tenant, email and the exact grants. Grants exist as pending
and start to count only when the subject is active with MFA. If the email already has a staff subject, that person
signs in and accepts; no second subject is made. At acceptance the inviter and the approver are judged again; if one has lost the authority, the invitation is void, so that nobody
leaves a way in for the days after a dismissal. The inviter sees the same in both cases, "invited" until acceptance, and never that the person works
elsewhere. The first two platform invitations come from the governed bootstrap of [ADR-032](../adr-proposals/ADR-032-identity-recovery.md) (D012-14), which runs
once for each security epoch and never by the decision of one person.

### Google sign-in

```mermaid
sequenceDiagram
  participant B as Browser
  participant G as API gateway
  participant I as S02
  participant P as Google
  B->>G: POST /player/v1/auth/federated/start (verified host)
  G->>I: start(realm, host, purpose)
  I->>I: store digest of state, nonce, PKCE verifier, host, purpose, 10 min
  I-->>B: redirect address, short pre-login cookie (Lax)
  B->>P: authorize with code challenge, state, nonce
  P-->>B: redirect to the exact callback of that host
  B->>G: GET callback (code, state, pre-login cookie)
  G->>I: complete
  I->>I: consume state once, compare with cookie and host
  I->>P: exchange code with verifier (outside a transaction)
  I->>I: check signature, algorithm, iss, aud, azp, exp, iat, nonce
  I->>I: one transaction: find or create by (realm, iss, sub), open session
  I-->>B: new session cookie, redirect to a listed local path
```

| Case | Result |
| --- | --- |
| Callback repeated or concurrent | The state is consumed once. The others get `SIGN_IN_AGAIN` and create nothing |
| Crash after the state was consumed | The person starts again. No identity was created |
| Known external identity | Signs in |
| Unknown, email equals an existing name | No link. The person is told to sign in and link from their settings |
| Unknown, registration allowed | A `PENDING` subject that must accept terms before it is active |
| Provider down | `PROVIDER_UNAVAILABLE`, other methods unaffected |
| Provider keys cannot be refreshed | Cached keys until their stated limit, then refused |

Linking: recent authentication at the highest enrolled level, purpose `LINK` stored with the state together
with the session. The callback itself carries no session; S02 checks that the stored one still lives ([callback](gateway-realtime.md#edge-authentication)). Unlinking obeys the "one method remains" rule. The email of the provider is stored as a hint and is
not a recovery address until verified here. Staff may use Google only if the realm policy allows it, always with a
second factor from EBENYRA.

Quality gates use a local synthetic provider with its own keys. No Google credential is needed or allowed in them.

### Attempts

- The strong delay is on the pair of subject and source network. For a subject alone there is a small delay with a cap, so that wrong attempts of others cannot keep
  a person out.
- **Failed second factors are counted for the subject over all sources**, once the first factor was right: at most 10 in any 24 hours (proposed). Beyond it, codes are refused from browsers without a device cookie of the subject, and the person
  is told that someone knows the password. It is a window and no lasting lock. A password changed **with a second factor**, or governed support, clears it. A recovery by mail does not: otherwise the holder of the mailbox could recover, try ten codes and start again. Recovery codes have the same limit. Right codes are never counted.
- Renewal inside a live session has its own small counter, so that attempts from outside cannot end the work of someone signed in.
- A browser that signed in before holds a device cookie (`__Host-`, digest stored, limited in number and life) with no authority. It counts only for the subject, realm and host that signed in with it, so that nobody gathers
  fresh attempts against others. It has a hard limit of its own and ends with a lock, recovery or change of method.
- Totals are counted for each realm and audience. Staff have reserved places. A flood at one brand does not stop another tenant.
- The source is stated by the gateway in its authenticated call. S02 would otherwise see one source for everyone.
- Refusals without a known subject are counted and summed by minute in the audit, not written one by one.
- Redemptions of a token or proof (factor completion, passkey sign-in, provider callback and terms, verification, recovery completion, invitation acceptance) that are refused count against their source; a source over its limit of failures gets `TRY_LATER` on all of them.
- Common passwords are refused when they are set.

## Sessions

| Property | Player | Staff |
| --- | --- | --- |
| Idle | 30 min | 15 min |
| Absolute | 12 h | 8 h |
| Recent authentication for a sensitive action | 10 min | 5 min |

Proposed values ([ADR-010, part](../adr-proposals/ADR-010-authorization-freshness.md)); policy can only shorten them.
The handle is 256 random bits. S02 stores its SHA-256, which is sufficient for a random secret. The handle is replaced
at sign-in and step-up, so a handle known before cannot be used after. It does not change on ordinary requests.
Idle time is extended by an evaluation of something that the person did, written at most once a minute. Whether a route counts as activity is fixed in the route table: commands do, and one explicit activity call. All
others, ticket renewal and reads included, do not, and no client can say otherwise; else an unattended screen would stay signed in all day. A dishonest client can still send activity, so the absolute limit is the real bound.

Someone who watches prices without acting is therefore asked again every 15 minutes. To keep that workable: a notice two minutes before, renewal in place with one factor (passkey
or TOTP), and the connection with its subscriptions goes on. Renewal works only before the end, extends idle time and nothing else: not the time of authentication, the level or the absolute limit. It replaces the handle, keeps the
session identifier; only failed codes are counted. At the absolute limit a full sign-in is needed. A longer idle time for a trading room is a choice of the owner (D012-7). **What
survives the session:** rules, families, locks and suspensions, since they rest on grants (D012-23).

Refresh families (slice C2b, only with an approved native client): access handle 10 minutes, refresh token used once.
A used token presented again within 10 seconds is refused without a new token and without revocation, because two
tabs or a lost answer cause this. Later, or a second time, the family is revoked. A thief who wins the race inside that
window keeps a working token until the real client refreshes: this is a residual risk, stated in the threat model.

## Evaluation

`POST /internal/v1/identity/evaluations`, callable only by registered presenters. Input: the kind and value of the
handle, target service, required and optional permissions, requested scope, access class. **S02 reads its clock before the first authoritative read. That time is `iat`**, and the lifetime runs from it. A slow
evaluation therefore shortens the use of a context and never lengthens a revocation. In this order, first failure denies:

1. The presenter may call this target with these permissions.
2. The handle belongs to a live session of the current security epoch, opened at this host if it is a player's; the subject is `ACTIVE`.
3. The audience of session, route and permissions is the same.
4. The scope kind matches the permission. The book belongs to the tenant. The directory is no older than 5 seconds, counted by the monotonic clock of S02 from the moment it **sent** the question to S01;
   an unknown book is looked up at S01 before the transaction.
5. The usable state of the book allows the permission.
6. Staff and integrations: grants that are in force and cover the scope, joined, minus restrictions. Players: the
   fixed self-service permissions, for a book of their realm.
7. Assurance and recency meet the risk class.
8. Account permissions: S03 names the account of this subject in this book. Its commercial state is judged by the
   owner of the operation, not here.
9. Optional permissions that are not held are left out. A required one that is missing denies.

The result is a signed context and a decision identifier, or a refusal. The person sees `FORBIDDEN` or, for a scope
that they cannot see, `NOT_FOUND`; the exact reason goes to the audit.

Precedence: restriction over grant; otherwise the union of grants. There is no order between grants, so the result
does not depend on when they were given. Grants of integrations can name only one tenant.

Decisions about mutations and all refusals are recorded. Reads are counted and sampled.

## Delegated administration

- A role version marks each permission as usable, delegable or both.
- A giver must hold every permission of the role as delegable, in a scope that contains the target scope, for at least
  the validity of the new grant, with MFA. The dynamic scopes `ALL_BOOKS` and `OPERATOR_BOOKS` can be given only by someone who holds that same scope or
  `TENANT` administration. Covering today's books is not enough, because the scope grows. One exception to the validity: during a tenant recovery the two recovery administrators may together give the Tenant Administrator template without an end to other people
  ([loss of administrators](../adr-proposals/ADR-032-identity-recovery.md#loss-of-administrators)).
- Nobody changes a grant or restriction of their own, approves one that they requested, or approves one that they receive.
- A **restriction** names a principal and books or the tenant, never an operator: so it stays with a book that changes operator. A shift lead or book administrator can
  restrict anyone in their own books, also a holder of a wider grant. That is the way to stop a person at night. Lifting takes two people. A restriction for books takes away only permissions of BOOK scope of trading, board, prices,
  models and feeds. It never touches `identity:*`, `tenancy:*`, `players:*`, approvals, or what belongs to the tenant (events, markets, catalogue): else a shift lead could switch off administrators and protective officers. Those need a restriction of tenant scope.
  One narrow exception exists for the night: `identity:restriction.desk` takes `events:write` and `markets:write` from a person in the whole tenant. Without it a dismissed trader with the Event Desk role could still cancel matches for every book. **The answer to a restriction lists what the person can still do**, and the runbook names whom to call for the rest.
  To find the person, the holder gets the list of people with trading authority in the own books, and the ticker names the originator. Each restriction sends a notice to the administrators; more than three by one person in an hour (proposed) are refused and raise an alert,
  since a stolen shift-lead session could otherwise switch off the desk. Suspending the book stays possible. At night a restriction is normally lifted in the morning; the runbook says so.
- Revoking and restricting answer with the books concerned. S13 lists the rules, families and locks by author, so that the shift knows what needs a new owner.
- A role version can be **withdrawn**: all grants of it stop. This is the way to end a dangerous permission, as a new version changes no existing grant.
  For a version with administration or approval permissions it takes two people.
- If the giver later loses authority, grants that they gave remain and appear in a review list. Removing them silently
  could remove the last operator of a book.
- Platform administrators can provision tenants and recover access. They hold no permission inside a tenant until
  a grant for that tenant is given to them for a limited time, by two people, visible to the tenant. The one exception is approving a change of a staff grant or staff restriction for which the tenant has no eligible approver. S02 finds that under the lock of TenantAccess; no other service can use it
  ([who may be the second person](permissions.md#two-person-actions)).

## API (internal)

| Group | Calls |
| --- | --- |
| Public, by the gateway | registration, verification, sign-in, factor, recovery, federated start and complete |
| Self | sessions list and end, sign-out, global sign-out, password change, factor enrolment, link and unlink |
| Administration | invitations, subjects (read, lock, unlock, disable, end sessions), roles, grants, restrictions, change decisions, review list, people with trading authority in a book |
| Integrations | principals, credentials, rotation, suspension |
| Workload | `evaluations`, `standing-authority`, `session-checks`, `jwks`, `facts`, `operator-change-effects` (S01), `security-chain?number=` (S01, S03, S35) |
| Recovery | status, attestations, reopening |

`standing-authority` is described in [delegated context](delegated-context.md#standing-authority). `session-checks` answers for up to 200 sessions and books at once which are still valid. Both serve a
registered workload for its own permissions only.

## Audit

`auth_audit` is append-only for the runtime role. A record has: time, actor (kind and identifier), presenter, scope,
target, operation, outcome, reason code, grant version, policy digest, decision identifier, correlation and a coarse
source. It has no email, address, handle or token.
