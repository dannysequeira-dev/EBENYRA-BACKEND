# Spec 012 — Design closure (C0)

Normative. Where this file and an older document of this package differ, this file holds. Authority:
[owner mandate](owner-mandate.md). Revised after the C0 security and operator rechecks
([reviews](evidence/c0-reviews.md)).

## F012-01 Delegated mutation binding

A `MUTATE` context authorizes one business operation. Beside the claims of version 1 it must carry:

| Claim | Content |
| --- | --- |
| `operation` | Canonical operation identifier of the route table, for example `s01.book.suspend` |
| `operationKey` | The idempotency identity of the command |
| `requestHash` | Lower-case hex SHA-256 over the fields below, each preceded by its length as a 4-byte big-endian integer: `ebenyra-request/1`, method, raw internal path as the owner receives it, number of query pairs as decimal text, each decoded name and decoded value (pairs sorted by name, then value), body bytes |

- Every name and value is length-prefixed, so no two queries share an encoding.
- The route table states for each `MUTATE` route where `operationKey` comes from: the body field `idempotencyKey`, or a
  derivation, the lower-case hex SHA-256 (64 characters) of length-prefixed parts: for partner proposals and snapshots,
  provider, tenant, book, the stream or watermark field that the request type has, and the body digest; for the pricing
  policy, tenant, book, `expectedVersion` and the body digest. No existing wire contract is changed to add a key.
- The gateway reads the body under its size limit, derives the key, computes the hash and asks S02; S02 signs what it is
  told and records it. The gateway forwards the same bytes.
- The owner recomputes hash and key from the request that it received, requires its own operation identifier for that
  handler, and refuses any difference with `401` before admission.
- A repeat of the same context within its life is a repeat of the same operation; the durable command receipt answers it.
  A retry after expiry gets a new context for the same key and hash. Another payload under the same key is
  `IDEMPOTENCY_CONFLICT`. `jti` is for audit only; nothing claims single use. On a route with a derived key and no
  receipt, the existing domain rule answers the repeat (expected version, or stream sequence and watermark).
- A tenant should keep at least three administrators: with two, a method reset of one needs the tenant statement.

## F012-02 Publication fence

A revoked trader is judged by S02. Whether a book may publish is a state that S14 enforces itself.

**Source.** A book's fence is `OPEN` only while its **usable state** (strictest of tenant, operator and book) is
`ACTIVE`. `DRAFT`, `SUSPENDED`, `CLOSING`, `CLOSED`, a suspended tenant or operator and closed mode are `BLOCKED`. Every
command that changes a usable state, including a change of operator, raises the `publicationVersion` of **every**
affected book in the same transaction. Fences are ordered by `(securityEpoch, publicationVersion)`.

**At S14.** A local fence row `(tenant, book, epoch, version, state)`.

- Only the answer to a pull confirms. The confirmation time is when **this process** sent that pull, on its monotonic
  clock, held in memory and never stored; it only advances. After a start nothing is admitted until the first answer.
- S14 pulls every 2 s. S01 may send a change at once: a pushed `BLOCKED` applies immediately; a pushed `OPEN` only
  triggers a pull.
- A lower `(epoch, version)` is ignored. An equal one with another state is an alarm and `BLOCKED` wins. A higher epoch,
  at or above S14's configured floor, replaces the fence and applies `BLOCKED` until an answer of that epoch says `OPEN`.
  So a restored S01, with a lower version under a raised floor, has a defined way back.
- A new publication or opening of an offer is admitted only if the fence, read under a row lock in the publishing
  transaction, is `OPEN` and confirmed at most 10 s ago. The publishing transaction has a deadline of 3 s. Withdrawals
  and suspensions are never refused by the fence.

**Two different refusals, so that an outage burns nothing.**

| Answer of S14 | Meaning | S13 |
| --- | --- | --- |
| `503 FENCE_UNCONFIRMED`, retryable | S14 cannot confirm. Nothing is stored under the key | As `UNKNOWN`: waits, at most 60 s, then ends with `AUTHORITY_WAIT`; no attempt is counted |
| `409 BOOK_BLOCKED`, final | The book may not publish | Work stops and waits for takeover; no attempt is counted |

**Reported states.** `SUSPENSION_REQUESTED` (committed at S01); `PUBLICATION_BLOCKED` (S14 acknowledged the version, or
13 s passed since S01 last confirmed `OPEN`: 10 s fence plus 3 s transaction); `EFFECTIVE` (17 s after the commit, when
no change context of the old state can be admitted; reads follow within 37 s). Every report also states the number of
live offers and their latest expiry, or `UNKNOWN` if S14 does not answer: suspension withdraws nothing, and blocked does
not mean the board is empty. A holder of `board:withdraw` has the whole-book takedown on the normal route, not only with
the takedown credential. No atomic change across databases is claimed. Accepted obligations are not touched.

The fence is required by configuration; it is off for the books of the Spec 010 and 011 suites until their cutover.

## F012-03 Protective authority

Until S04 and S05 exist:

- Restrictions of class `COMPLIANCE` or `PROTECTIVE` can be placed and **can be lifted by nobody**. No permission to
  release them exists. `players:case.end` and `players:case.decline` do not exist.
- Only `COMMERCIAL` restrictions can be lifted, by two people of the commercial class.
- An account is **never reopened** if it was closed as `PROTECTIVE` or `BY_PLAYER`, or holds a compliance or protective
  restriction, or its identity has an open case or request.
- The restriction put on a new account because of a protective restriction, request or case of the identity is of class
  `PROTECTIVE`.
- Releasing `RECOVERY_HOLD` after a restore leaves the mark `PROTECTION_UNKNOWN` on every account of the book, which
  denies eligibility until S04 and S05 exist.
- Missing protective information denies eligibility.
- Placing a protective restriction cannot be undone in this spec, so the screen or command shows the identity concerned
  and requires explicit confirmation.

## F012-04 Policy history

- `policy_version`: content, immutable once submitted.
- `policy_publication`: append-only events `PUBLISHED` or `WITHDRAWN` with bundle, sequence, version, `effectiveFrom`,
  `recordedAt`, requester, approver and reason.
- Effective at `t`: the live publication (published, not withdrawn) of the bundle with the greatest `effectiveFrom <= t`.
  Intervals are `[effectiveFrom, next effectiveFrom)`.
- Publication and withdrawal both require `effectiveFrom` at least 15 s after the database clock, read **after** the
  bundle lock. That exceeds the 5 s transaction limit plus the 5 s age of the directory copy of S02 plus a margin for the
  difference between clocks. One live publication for a bundle and instant,
  enforced under the bundle lock and by a primary key on a live-position table. Only a publication that is not yet
  effective can be withdrawn, by an authorized, recorded event. A correction is a new version from now on.
- Every publication stores the version of the key registry that judged it. Operator assignments and jurisdiction
  bindings are append-only intervals. Therefore the answer for a past instant, within one epoch, never changes.

## F012-05 Combination operators

Each key of the registry declares a value type, the levels that may state it, whether it is mandatory and one operator.

| Operator | Result | Keys |
| --- | --- | --- |
| `INTERSECT` | Intersection of the stated sets; an empty result is unresolved | allowed sign-in methods |
| `ANY_REQUIRES` | `true` if any level says `true` | player MFA required, step-up required |
| `MINIMUM` | Smallest stated number | maximum idle and absolute session minutes |
| `MAXIMUM` | Highest stated assurance level | minimum assurance |
| `ALL_PERMIT` | `true` only if at least one states `true` and none states `false` | public browsing, player registration, product availability |
| `NEAREST` | Value of the most specific level | locale, presentation |
| `BINDING` | The one value set at the permitted level; two different values are unresolved | KYC and protection policy references (jurisdiction level) |

An unknown key is refused. No value for a mandatory key, or an unresolved combination, denies what depends on it. A key
also declares its **required levels**: if a required level says nothing, the key is unresolved, so that a book alone
cannot decide a protective matter on which the platform is silent. Sign-in methods, MFA, session limits, assurance,
player registration and public browsing require the `PLATFORM` level. A product is available only if the book declares it
**and** policy permits it. `POLICY_WIDENS_PROTECTION` now means: a lower level that states a value which its operator
would ignore as wider than a higher level, and is refused at submission.

## F012-06 Directory and chain

- `directory_change`: `(epoch, position, recordType, recordId, record, previousDigest, digest)`, appended in the same
  transaction as the business change under the lock of the directory head. Positions are `1, 2, 3...` in an epoch.
- `record` is the whole current state of that entity in the canonical encoding `ebenyra-directory/1`: fields sorted by
  name, each name and value preceded by its UTF-8 length as a 4-byte big-endian integer; numbers as decimal text; absent
  fields omitted.
- `digest = SHA-256(previousDigest || canonical(epoch, position, recordType, recordId, record))`. Position 0 is
  `SHA-256("ebenyra-directory/1" || epoch)`.
- `GET /directory?epoch=&after=&until=` returns at most 100 changes with `after < position <= watermark`, in order, with
  `nextAfter` (last delivered position), `watermark`, `afterDigest` and `watermarkDigest`. The first page fixes the
  watermark; later pages pass it as `until`. A reader advances only to `nextAfter`. Another epoch answers
  `409 POSITION_EXPIRED` and the reader starts at 0.
- Lists are encoded as fields `name.0`, `name.1`, ... in their order; a nested record as `name.field`; the epoch as
  decimal text. Test vectors are shared by producer and readers.
- Opening a new epoch first appends the whole state of every entity, before the feed answers.
- One publication may rewrite at most 500 book records; above that it is refused.
- A reader of the directory refreshes in the background only. While its copy is stale it answers `UNKNOWN` or denies and
  never fetches within the request of its caller, so no synchronous chain S01 to S02 to S01 can arise.
- A reader verifies the chain. A watermark below its `after`, or an `afterDigest` that differs from what it holds, is a
  difference: it denies and does not renew its freshness.
- The age of a copy counts from the sending of the request that **fixed the watermark**, not of the last page.

## F012-07 Clocks and freshness

- Age of a copy is measured on the monotonic clock of the asker from the moment of **sending**.
- A verifier takes the time of S02 from the key-set answer, **anchors it at the midpoint** of its monotonic send and
  receive times, and advances it by its own monotonic clock; it judges `iat` and `exp` by that time, so a step of its
  wall clock changes nothing and the error is at most half the round trip. It measures every 60 s. With a round trip above
  4 s (uncertainty above 2 s), or no good measurement for 10 minutes, it **refuses contexts**.
- Bounds (conditional engineering bounds, not measurements): change admission 12 s after a revocation commits (context
  10 + uncertainty 2); read 32 s; suspension of a book 17 s for changes and 37 s for reads through contexts, 13 s for new
  publication (F012-02).
- Undeclared restore seen by S01: checks start at a fixed rate of one every 10 s with a 3 s deadline; a timeout neither
  counts nor resets the count of differing answers. **While every check is answered**, detection is at most 26 s after
  the restored S02 answers, the last change admitted at most 43 s and the last read at most 63 s after it. An unanswered
  check adds its interval. This replaces the earlier 37 s and 57 s.

## F012-08 Tenant actor references

S02 keeps `(tenantId, subjectId) -> actorRef`, random, stable and never reissued, and `(tenantId, sessionId) ->
sessionRef`. A context of scope `TENANT` or `BOOK` for a staff principal carries `actorRef` as `sub` and `sessionRef` as
`sid`; the global identifiers leave S02 only in `PLATFORM` scope. Histories, tickers, facts and exports of a tenant name
`actorRef`. `standing-authority` takes tenant and `actorRef`; one that S02 does not know, for example after a restore,
answers `UNKNOWN`, never `DENIED`. One exception: the recovery feed of staff subject security facts, read only by the S01
workload, holds subject identifiers and is never shown or exported. Investigating across tenants needs
`identity:actor.resolve` in platform scope and is audited.

## F012-09 Open review findings

| Finding | Resolution |
| --- | --- |
| FS3-1, FS3-4, FO3-3 | F012-03: no protective release exists |
| FS3-2 | `POST /staff-sessions/revocations`: one platform security principal ends sessions of up to 500 listed subjects or of all staff of a tenant, with an incident identifier and reason; audited; grants nothing and unlocks nothing |
| FO3-1 | A recovery role holds only the appointment of Tenant Administrators. It gives no operational grant, so its expiry ends nothing else |
| FA3-1 | A recalculation key is family identity plus an attempt identity that includes the responsibility sequence |
| FA3-2, FO3-4 | A family whose authority is `UNKNOWN` contributes no new alternates; the main price goes on under its own rules; alternates of that family are omitted, so S14 withdraws those of the previous generation. It is reported as `UNKNOWN`, never as denied |
| FO3-2 | Platform containment of staff **subjects** is limited by distinct affected subjects in an hour for each actor (lock 3, disable 3); session revocation is the bulk command above |
| FO3-5 | Restoring tenant administration needs the statement of the tenant recovery authority, checked against the registered key, not against a contact the platform states |
| FS3-3 | As FO3-2; staff restrictions 3 distinct persons in an hour for one actor. No limit applies to protective restrictions of players |
| FS3-5 | A false rollback alarm is cleared only if the peer then reads at its stored number the digest it stored: history is intact. Otherwise only a declared recovery. The clearing statement is bound to peer, epoch, number and digest and is single use |
| FS3-6 | `identity:restriction.desk` does not change who is a usable administrator |
| FA3-3 | A book named inside a `TENANT` command must belong to the tenant of the context; it is checked by the service and grants nothing |
| FA3-4 | F012-07 |
| FA3-5 | A-STF-09 and A-STF-10 are parts in C3 and C4 and pass in C5b and C7 at the earliest |

## D012-14 recovery, four capabilities

| Capability | Who | Limits |
| --- | --- | --- |
| Emergency containment | Platform security principal | Lock, disable, end sessions, restrict. Grants nothing |
| Temporary recovery administration | Two platform administrators | At most two recovery administrators of one tenant for at most 24 h, whose only permission is to appoint Tenant Administrators |
| Restoring regular administration | Recovery administrator **plus** a statement of the tenant recovery authority | See below |
| Protective and regulatory authority | Nobody in this spec | F012-03 |

**The rule.** An **administrative grant** is any grant, whatever its role is called, that carries usable
`identity:grant.write` or `identity:change.approve` in tenant scope. For a tenant that has ever had an activated book, or
has had two usable administrators once (a persistent **administration mark**, never cleared), every act that creates or
revives the use of an administrative grant needs either two usable administrators of that tenant or a tenant statement:
granting, inviting, confirming after a factor reset, attesting after a declared restore, unlocking or enabling the
subject, lifting a restriction on it. Any replacement of a subject's methods, by unlock, recovery or reset, leaves its
administrative grants unconfirmed. The platform as second person never applies to administrative grants of a marked
tenant. "The first administrators" of the Platform Administrator template works only before the mark is set. Where
[ADR-032](../../docs/adr/ADR-032-identity-recovery.md) lets recovery administrators appoint or platform staff lift tenant
restrictions without this, it is superseded.

**The statement** names purpose (`RESTORE_TENANT_ADMINISTRATION` or `ATTEST_AFTER_RESTORE`), environment, deployment,
tenant, epoch, each appointee by verified login name and subject reference, a single-use identifier and an expiry of at
most 24 h; signed Ed25519 by the registered tenant recovery key.

**Life of the tenant recovery key**, held by S02:

- Registered by two platform administrators, with a signature over a challenge (proof of possession) and the key
  fingerprint confirmed with the tenant outside the platform. A registered key and two named holders are required
  **before the administration mark can be set**: without them a second usable administrator cannot be completed and no
  book activates.
- Replaced only with a signature of the old key plus two usable Tenant Administrators.
- A lost key cannot be replaced by the platform. The tenant stays restricted and the loss is an alert and an explicit
  blocker; how a real tenant proves itself again is part of RB-17.
- Registration and replacement are entries of the S02 security chain.
- So that a restore of S02 cannot revive an old key or forget the mark, S01 keeps for each tenant the public key, its
  fingerprint and version, and the mark, read from S02's facts. In closed mode S02 imports them and refuses every statement while its own
  record differs.

Without a valid statement no administrator is created. Containment stays possible.

## Sources read in C0 and what they change

See [source notes](references/source-notes.md). Passwords used as the only factor must have at least 15 characters and
staff passwords at least 12; no composition rules; 128 characters allowed; a blocklist is applied (NIST SP 800-63B-4
3.1.1.2). Argon2id starts from RFC 9106's second recommendation or the OWASP minimum, chosen by measurement in C2 and
never below 19 MiB, t=2. ID tokens are checked per OpenID Connect Core 3.1.3.7 with an algorithm allow list and explicit
audience (RFC 8725). PKCE and exact redirect matching per RFC 9700. TOTP accepts each step once (RFC 6238 5.2).

## C2 clarifications

Gaps found when C2 was planned in detail. Each takes the stricter option.

1. Staff sessions: fixed ceilings in S02 (15 min idle, 8 h absolute); players 30 min and 12 h. Policy only shortens.
2. Assurance: S02 maps its levels L1, L2, L3 to the S01 policy names AAL1, AAL2, AAL3 explicitly, only to compare
   against a policy requirement and without claiming equivalence to a standard. An unknown value denies.
3. Sign-in methods are the closed set `local`, `google`. An unknown value denies.
4. S02 creates player realms. A book policy record whose realm belongs to another tenant in S02 denies.
5. A host without a brand (portal) has no single book policy: sign-in there is refused in C2.
6. Inviter authority is a port with no deployed adapter until C3, so only bootstrap invitations complete when deployed.
7. After a new epoch, held subjects stay closed until the imports of C3 and C4 exist.
8. A bootstrap acceptance by an existing staff email resets all sign-in methods of that subject and may move it from
   recovery hold to active. Nothing else does.
9. Bootstrap replacement statements are accepted while fewer than two usable administrators exist. Usable in C2:
   active, second factor enrolled, accepted bootstrap intent.
10. Federated provider metadata loads on first use, so S02 starts without the provider; sign-in by it fails closed.
11. A Google-only player has no verified recovery address until one is verified by mail.
12. Second-factor secrets are encrypted with a versioned key supplied as a runtime secret (synthetic in sandbox);
    custody and rotation in production stay under RB-2.
13. Synthetic mail and provider adapters are not in production images; the HTTP adapters refuse when unconfigured.
14. S02 records ordered security facts from C2; the S04 chain of C3 is seeded from its state.
15. The terms version is a book policy value owned by S01 when present; otherwise S02 uses a configured version that
    it stores with the acceptance.
16. A provider sign-in is recent authentication only when a verified `auth_time` of the last 5 minutes proves it
    (`max_age=300` is requested). Otherwise a change of a method asks for the enrolled second factor or, without one, a
    mail link bound to the session. The session opened by the acceptance of the terms never counts as recent.
17. Above the failure or request total of a realm, sources that failed or asked little are still heard and sign-in is
    slowed; a realm is never closed to everyone. Sources are also limited by IPv4 /24 or IPv6 /48.
18. The password asked inside a live session has a counter of that session, not the public limits.
19. This repository names no authority keys. Keys marked synthetic count only where insecure transport is allowed.

## C3 clarifications

Gaps found when C3 was planned in detail. Each takes the stricter option.

1. A change stores the scope kind of its requester. A decision from the other principal namespace (tenant actor reference
   against platform identifier) is refused, so that one person cannot be two.
2. Standing authority takes the scope kind explicitly; anything ambiguous is `UNKNOWN`.
3. Delegation ceilings are configured in `ebenyra.delegated-context.presenters`; the delegating caller holds no direct
   permission. `infrastructure/platform` stays unchanged.
4. Owners require the exact scope kind. `tenancy:platform` is replaced by PLATFORM scope.
5. The gateway presenter is named `api-gateway`.
6. An evaluation for `MUTATE` without operation, operation key and request hash is refused (F012-01).
7. Freshness and expiry at a verifier follow F012-07, not its wall clock.
8. A book unknown to S02 is denied without a call to S01 (F012-06).
9. "Usable administrator" needs both `identity:grant.write` and `identity:change.approve`; "administrative grant" is
   either one.
10. Removing a hostile administrator with the platform as second person stays (A-STF-18): it creates and revives nothing,
    so D012-14 does not bar it.
11. Restoring regular administration needs two recovery administrators and the tenant statement.
12. The number of usable administrators is answered with standing authority; a stale directory answers `UNKNOWN`.
13. Scope kind of a permission is a set. Every two-person action is CRITICAL. The Platform Administrator template gets
    `identity:grant.write` and `identity:staff.invite` in PLATFORM scope, only to appoint first administrators.
14. S01 reads staff security facts only, never the facts of players.
15. A new epoch admits only status and imports until the import of S01 is recorded. Players stay held until C4.
16. S01 verifies the clearing of a false alarm with its own keys in the image; without keys it refuses.
17. The security chain uses the F012-06 encoding with its own domain tag, seeded over the existing facts.
18. S02 persists the directory position and digest; its first full read after a start must pass through them.
19. Evaluation denies the write half of a pair that an operator change made incompatible.
20. Limits on lock and disable follow F012-09; bulk session revocation covers at most 500.
21. A CRITICAL action needs the highest enrolled level, at least L2, within 5 minutes.
22. No human path is deployed in C3: images name no authority keys and the gateway comes in C5.

## C4 clarifications

Decisions of C4 (S03 player-account). Where they differ from a contract or an earlier section, they hold.

1. **S02 does not call S03 inside a transaction.** An evaluation that asks for an account permission resolves session
   and subject in one snapshot, asks S03 outside any transaction, and judges everything again in a second snapshot that
   has to find the same subject. `iat` stays the time at the start. An S03 that is not configured or does not answer is
   `ACCOUNT_UNAVAILABLE` (503, retryable) for a required permission and leaves an optional one out.
2. **The class of a restriction is enforced.** `players:restrict` is taken together with `players:restrict.commercial`,
   `.compliance` or `.protective` (S02 V7). The role templates that restrict or delegate have a second version; a grant
   of the first version restricts nobody until it is granted again.
3. **The release of the recovery hold** is `players:recovery.release`: critical, two people, held by **no** role
   template. Until the owner names the holders, a hold stays. This is a release blocker.
4. **S02 imports a new epoch only after S01 and S03 were read.** S03 gets the security facts of players from
   `/internal/v1/identity/player-security-facts` with `identity:player-security.read` (not `identity:facts`). A missing
   or silent S03 leaves the import pending. What is imported only restricts.
5. **A lost `SubjectUnlocked`** counts like a lost change of credentials: the subject is locked after the restore.
6. **S03 owns its outbox** (the epoch is part of the event identifier; a fact of tenant scope names no book). There is no
   `ProtectiveCaseEnded` and no column to end a case or decline a request. A reopened account is `SUSPENDED` by a
   commercial suspension, also when nothing else is outstanding. A `PERMITTED` of S04, S05 or S18 is treated as
   `UNAVAILABLE`/`NOT_MATERIALIZED` while they do not exist. The terms version is a configured value equal to that of
   S02. Row-level security is enabled on the tenant tables as a second layer only.
7. **The guard row of the identity in the realm** is locked by every restriction, closure, lifting and reopening, not
   only by joining, protection and cases.
8. **Open:** the staff lock and unlock of a player (`identity:player.*`) is not built by C4.
9. **Holds and protection.** On hold are joining again, preferences, profile, lifting, reopening, closure by staff,
   agent assignment. Restrictions, suspensions, cases, self-protection and the player's own request to close still work:
   they only take away. While the security epoch is above 1, every account, one opened after the restore included, is
   `PROTECTION_UNKNOWN` and its eligibility is never `PERMITTED`: a restore loses what was placed after the backup, and
   an identity that joins again leaves no trace of it. This lasts until a copy of the protections outside this database
   exists.
10. **The book is read one at a time** from `/internal/v1/tenancy/directory/books/{id}` when a player joins, outside the
    transaction. It is not the chained feed: S03 witnesses S02 and not S01, and an S01 that does not answer means that
    nobody joins.
11. **Closure.** A player's closure takes effect at once unless the account is suspended; then it is a request, and a
    closure that staff approve for it is recorded `BY_PLAYER`. A protective closure also needs
    `players:restrict.protective`.
12. **A protective closure protects the identity.** Beside closing, it puts a `PROTECTIVE` restriction on the account,
    whoever the closure is recorded as. A new account of the identity opens restricted, and no account of the identity
    is reopened while any of them holds a protective restriction (F012-03). The approver holds
    `players:restrict.protective` too, and the requester is asked about both permissions.
13. **Reasons.** The reason code of a restriction, the causes of history that carry one and the reason of a closure are
    read only by staff who hold the permission of the class; a reason that staff wrote for a closure takes the
    compliance or protective permission. A player sees the state, what is blocked and `NOT_DISCLOSED`. Staff still see
    the class of a restriction, which says who may act on it.
14. **Receipts and private content.** A command key belongs to one tenant, caller and book. What a receipt keeps of
    private fields is an HMAC under a key derived from the versioned profile key; a repeat across a rotation of that
    key is refused as another payload.

## C5 clarifications

Decisions of slice C5-1 (edge foundation). Where they differ from a contract or an earlier section, they hold.

1. **The edge filter replaces the workload filter in the gateway only.** `infrastructure/edge-authentication` is
   imported by the gateway; it removes the `serviceAuthFilter` definition and registers its own filter at the same
   order. The platform module is unchanged. A legacy route still goes through `ServiceAuthFilter`, and the start is
   refused for a legacy route unless plain HTTP is allowed, which is the mark of an isolated sandbox.
2. **Operation keys of routes without `idempotencyKey` (F012-01).** The key is the derived key of tenant, book,
   resource (internal path), expected version and the SHA-256 of the body. No route of the edge groups of this slice
   needs it: every change of S01 and S03 carries `idempotencyKey`.
3. **Delegated bodies are at most 64 KiB.** The gateway refuses a larger one as `REQUEST_TOO_LARGE` before it asks S02.
4. **The record of decisions keeps an HMAC of the request hash** under a versioned runtime key
   (`EBENYRA_DECISION_KEY_1`). The context carries the hash of F012-01 as before. Rows written before this change keep
   their unkeyed value.
5. **Limits.** Before S02 has answered, the source is counted; after it, the person, the tenant, the book and the
   service. They are held in memory for each instance.
6. **Hosts.** Only the host of a brand is resolved to a book. A tenant portal is not resolved by S02, so the choice
   among books by `Ebenyra-Scope` does not exist yet: a player host means one book, and another scope is `404`.

## C5-2 clarifications

Decisions of slice C5-2 (publication fence, S14 and S35 behind the gateway). Where they differ from a contract or an
earlier section, they hold.

1. **The fence is off until it is enabled for a deployment** (`EBENYRA_FENCE_ENABLED`). S14 has no list of books, so
   the books that are pulled are configured; when enabled, a book that is neither named nor exempt never publishes.
   A page names at most 50 books in one parameter.
2. **Route groups.** `board`, `experience` and `ticker` change to people one at a time
   (`EBENYRA_DELEGATED_GROUPS`); a group that is not named keeps its workload tokens. Live sessions and streams are
   not a group before C5a.
3. **Directions.** Putting on, resuming and closing need `board:write`; taking off and suspending need
   `board:withdraw` or `board:write`, which workloads already hold.
4. **Takedown of a book keeps no receipt.** A repeat takes off what is on then, which is the domain rule. An answer
   lists what came down, what did not and where to go on; a batch is at most 50 events or about 5 s.
5. **A blocked book in S13.** An instruction that ended `BOOK_BLOCKED` uses no attempt and no followed input; S13 asks
   again after 30 s, doubling up to 5 min.
6. **Unanswered sign-out.** The session cookie is removed (A-OPS-07) and the handle moves to an `-ending` cookie of at
   most 12 h that only a sign-out reads, so the only copy is not lost while the session may live.
7. **Places before a session is proven.** A quarter of the places is not open to players; requests of routes that need
   no session share a smaller pool for each audience, and a source a few of it. IPv6 counts by /64. A caller that sends
   an invented session cookie from many sources still takes player places until S02 refuses it; the network edge limits
   that.
8. **A command on S02 names one tenant.** The tenant of its path or body is the tenant of `Ebenyra-Scope`; `platform`
   is stated exactly when no tenant is named.
