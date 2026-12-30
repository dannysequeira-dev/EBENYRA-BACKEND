# Spec 012 — Acceptance matrix

Status of **every** row: **not implemented, not tested**. A row passes only when its evidence exists for a clean commit. Kinds: U unit, D database with the
runtime role, R race, C contract, E end to end, G gate, L drill. Each refusal also shows that nothing was written.

## Organization

| ID | Requirements | Owner | Expected | Kind | Evidence |
| --- | --- | --- | --- | --- | --- |
| A-ORG-01 | TEN-01, 02, GW-05 | S01 | Two tenants with several operators, books and brands work side by side. A change or an exhausted limit in one has no effect in the other | D E | Test report with counts before and after |
| A-ORG-02 | GW-02, AZ-05 | all owners | For every endpoint: identifier of the other tenant in path, query, header or body gives 404 or 403 | C E | Generated list of endpoints and results, none missing |
| A-ORG-03 | AZ-05, GW-02 | all owners | The same for another book of the same tenant | C E | the same |
| A-ORG-04 | TEN-03, 04 | S01 | A new book is not operational. For each condition missing alone, activation is refused and names it | D | One case for each condition |
| A-ORG-05 | TEN-05, AZ-01, 14, 16 | S01, S02, S13, S14 | A suspended book admits no change later than 17 s after the commit, **the last guarded transaction of automatic pricing passes within 15 s**, open offers lapse; reads, suspending, locking, stopping a rule and taking off the board work; other books go on, except rules that follow the suspended one; after the end of the suspension a rule waits for takeover. No instruction, also one admitted before, publishes in a blocked book (A-FNC-01) | E | Measured time |
| A-ORG-06 | TEN-03 | S01, S02 | Suspending a tenant or operator makes its books unusable; lifting restores exactly the former states | D E | States before and after |
| A-ORG-07 | TEN-08, 12 | S01 | A missing mandatory key gives `UNRESOLVED` and blocks what depends on it. No default appears | U D | Cases by key |
| A-ORG-08 | TEN-07 | S01 | Precedence by the three rules; widening a protection is refused at submission and at resolution | U | Property tests |
| A-ORG-09 | TEN-04, 05 | S01 | Activation against suspension of book, operator or tenant, against a change of operator, and against a (first) publication of policy: one stated state, complete history, no deadlock | R | Repeated barrier test |
| A-ORG-10 | TEN-06, 09 | S01 | Publication needs a second person and the same digest; versions do not overlap; the policy of any past time is reproduced | D R | Reconstruction with digests |
| A-ORG-11 | TEN-10, SES-06 | S01, S02 | No proof, no resolution. One live binding for a host in a race. A failed check ends the sessions of that host. A domain that alone gives no answer fails at the second attempt within the hour; if control domains fail as well, states stay, for 6 hours at most. A released host waits before another tenant may bind it | D R E | Synthetic resolver log |
| A-ORG-12 | TEN-11, RB-7 form | S01, S02 | A transaction that commits late is not skipped. A copy older than 5 s denies. Two future policy versions take effect at their second. Two publications at different levels leave the right resolved values | D R | Late commit test |
| A-ORG-13 | ADR-027 | S01 | JPA and JDBC parts of one command roll back together; a stale entity cannot overwrite direct SQL; numbers and plans of queries are recorded | D | Test report, plans |

## Staff

| ID | Requirements | Owner | Expected | Kind | Evidence |
| --- | --- | --- | --- | --- | --- |
| A-STF-01 | AZ-04, IDN-01 | S02, gateway, S13 | One trader, one session, works in A1 and A2 with explicit scope; tenant B is invisible | E | Trace of commands and audit |
| A-STF-02 | AZ-03, 05 | S02 | Write in A1, read in A2, nothing in A3 | E | Matrix of answers |
| A-STF-03 | AZ-04 | S02 | With `ALL_BOOKS` a new active book works without a new row. With selected books it does not. Before activation it does not trade | D E | Row count unchanged |
| A-STF-04 | AUT-12 | S02 | No staff permission without MFA, also for a session opened before MFA was removed | E | |
| A-STF-05 | AZ-07 | S02 | A giver cannot exceed their permissions, scope or validity. A holder of every present book of an operator cannot give `OPERATOR_BOOKS`. One person alone cannot give or invite with any permission that counts for two people, in any scope | U D | Table of attempts |
| A-STF-06 | AZ-02, 07 | S02 | No self-grant. A new role version changes no grant | D | |
| A-STF-07 | AZ-13 | S02, S14, S13 | Revocation against command: only the two stated results, and none admitted later than 12 s after the commit, also with clocks 2 s apart in either direction and with a pause between the read of the grants and the signature | R E | Distribution and maximum time |
| A-STF-08 | AZ-10 | S02 | Two administrators remove each other at once, by grant, restriction, role withdrawal, factor or disabling: one usable remains, no deadlock. A restriction for one book changes nothing in this. One administrator alone cannot bring three down to one. A lock is not refused and raises an alert | R | |
| A-STF-09 | AZ-08 | S01, S02, S03, S11 | One person cannot do both. Changed content, a requester who since lost authority or is locked, a receiver as approver, or S02 not answering: refused | D R | Cases for each action of the list |
| A-STF-10 | AZ-12 | S02, S01, S03, S11 | A platform administrator is refused in a tenant without a grant, except for the decision about a staff grant or staff restriction that has no other eligible approver. Refused in the same situation: release of a player, end or decline of a case, unlock of a player, closing, policy, model, role, integration, book. A grant for the platform ends by itself; the tenant sees both; no role holds a financial or recovery permission | U E | Dump of the catalog |
| A-STF-11 | AUT-01 | S02 | An invitation works once, for its email, with its grants, and gives nothing before MFA. It is void if inviter or approver has lost the authority before it is accepted | D E | |
| A-STF-12 | AZ-14 | S13, S02 | Rules and families: no guarded transaction of S13 passes later than 10 s after the responsible person lost authority, was locked or disabled; they wait for takeover. If S02 or S01 is silent, at every step (unpriced, priced, perhaps sent), in a pass longer than 10 s and for two hours: no rule is ended, nothing is sent, no attempt is counted, waiting ends after 60 s, a person's instruction is not blocked, the alert fires. Afterwards a **new** price is asked, also for unchanged inputs and for a family whose unpublished main price S12 holds from the ended work, and no price from before goes live. A family of a denied person adds no lines to a main price from anyone's rule. A denial after a lost answer of S14 is settled by S14, never as a false failure. The time to the last lapse is recorded | E | Measured times, states at each step |
| A-STF-13 | AZ-03 | S02 | A grant ends at its time without a job | U D | Injected clock |
| A-STF-14 | AZ-02, 06, 09 | S02 | A restriction wins over every grant and stays with a book that changes operator. Incompatible pairs are refused across grants, and a change of operator that would create one is refused. A withdrawn role version gives nothing | U D | |
| A-STF-15 | WL-04, AZ-11 | S13, S14, S12, S10 | Histories name workload and person, for suspensions and follow rules as well; the staff ticker names the person. Old rows are unchanged. The previous images of S13 and S35 work on rows of the new ones. No player channel carries an originator | D E | Checksum of old rows |
| A-STF-16 | AZ-11 | S13, S14, C5b services | A repeated key by another person is a conflict and shows nothing of the first. S13's own repeated call at S14 is no conflict | D E | |
| A-STF-17 | AZ-15 | S02 | One person works for A and B. Administrators of A cannot lock, reset, enable or sign out the subject, end nothing in B, and see no sign of B, also at the invitation. After a platform reset the grants of B wait for B, and critical ones for two people; enrolment without the code handed over outside the mailbox is refused | D E | Table of operations |
| A-STF-18 | AZ-08, 10 | S02 | A tenant with exactly two administrators: ordinary changes work; a grant for one of them needs the platform; with one left, with none left, and with a hostile last one, platform recovery leads back to two **regular** ones with grants without an end, to whom the recovery administrators gave them, and never to themselves; nothing else outlives the recovery. With two usable ones recovery is refused. One of two removes a hostile other with the platform as second person. Former administrators are notified | E | |
| A-STF-19 | WL-02, AZ-14 | S13, S02 | A rule that follows another book is accepted with both permissions in both books, and refused without them in the source book, or without an answer | E | |
| A-STF-20 | AZ-16 | S14 | With S02 and S01 down the takedown credential reads the board and takes an event, an offer and a whole book off, more than once in an incident, says what it took down, raises an alert, and is refused for everything else, for another tenant, after its expiry or replacement and from the edge | E L | |
| A-STF-21 | AZ-06, 15 | S02, S13 | A shift lead restricts a holder of `ALL_BOOKS` in the own books, alone; lifting takes two; the books and rules concerned are listed. Administrative, player and approval permissions of the person stay, and events and markets too unless `identity:restriction.desk` was used, which takes nothing else; the answer lists what stays. The shift lead finds the person in a list of the book. The fourth restriction in an hour is refused with an alert | E | |
| A-STF-22 | AZ-01, 05, 08 | S06, S07, S10, S11 | With any grant for single books, or `ALL_BOOKS`, nobody changes an event, market or catalogue entry; with `TENANT` scope they can create, change and end one, references at S06 and S07 included, also while a book is suspended; a book of another tenant in the command is refused. One person covers an approved model with unchanged distribution, not with a changed one | E | Table of attempts |
| A-STF-23 | AZ-13 | S02, S13, S14, S35 | A `READ` context held back is sent straight to the owner: refused later than 32 s after a revocation, and later than 37 s after the change of state of a book, with clocks 2 s apart and a pause before the signature | R E | Maximum time |
| A-STF-24 | AZ-16 | S13, S14 | With `trading:protect` or `board:withdraw` alone nobody can lift a suspension, unlock, resume, write or take over a rule, put on the board or close an offer. A family stopped that way loses its lines and holds up no other | E | Table of attempts |
| A-STF-25 | AZ-14 | S13 | Takeover of 100 rules and families: key, version, content, history, author and expiry are unchanged, the takeover itself recalculates nothing, the responsible person is named, rules without a live offer are listed. A late denial of the former person changes nothing. Refused for that item: changed version or digest, another takeover meanwhile, expired, no permission in the book or source book. What nobody took over stops when the window ends. After a rollback nothing that waited runs again | D R E | Digests before and after |

## Players

| ID | Requirements | Owner | Expected | Kind | Evidence |
| --- | --- | --- | --- | --- | --- |
| A-PLY-01 | PA-01, 04, 07 | S03 | One identity has accounts 1001, 2001 and 3001 in three books, with different UUIDs that never change | D E | |
| A-PLY-02 | PA-01, 03 | S03 | Parallel joins and repeated commands give one account | R | |
| A-PLY-03 | PA-02 | S02, S03 | Sign-in creates no account. Another brand of the book leads to the same one | E | |
| A-PLY-04 | RT-03, GW-02 | S03, S35 | The identifier of another account gives 404, also of the same person in another book | E | |
| A-PLY-05 | PA-04, 05 | S03 | Suspension in B leaves A, C and the session as they were | E | |
| A-PLY-06 | PA-05 | S02, S03 | An identity lock ends every session within the limit and changes no account | E | Measured time |
| A-PLY-07 | GW-02, SES-06 | gateway, S02 | Host of A with scope of B, or a session handle of another brand, is refused. In a portal, a change of book is judged again each time | E | |
| A-PLY-08 | PA-11 | S03 with synthetic authority | A protection on the subject applies in a new account of another book. After a self-protection in A, joining B at the same time or later gives a restricted account, and an officer is alerted. One officer alone cannot decline the request | R E | |
| A-PLY-09 | PA-10, IDN-03 | S03 | Every combination of outcomes. Without S04 and S05 never `PERMITTED`, in every profile | U C | Full table |
| A-PLY-10 | PA-06 | S03 | Closing keeps history. Joining again is refused, whoever closed it. Reopening by two people gives the same account with its restrictions | D | |
| A-PLY-11 | PA-09 | S03 | One person restricts, two release a `COMMERCIAL` restriction; compliance and protective restrictions cannot be lifted by anybody | D R | |
| A-PLY-12 | PA-08, 12 | S03 | Search is bounded and masked; a reveal is in the audit; staff of B see nothing of A | E | |
| A-PLY-13 | GW-07 | gateway, S35 | Anonymous reads only for books that allow it, and only public routes | E | |
| A-PLY-14 | ADR-027 | S03 | As A-ORG-13 | D | Test report, plans |
| A-PLY-15 | PA-13 | S03, gateway | Each cell of the table "what a player can do" | E | Full table |
| A-PLY-16 | PA-14 | S03 | A case restricts every account of the identity, one command each; one failure is visible and repeated; a new account opens restricted | D E | |

## Authentication

All with the synthetic provider and mailbox.

| ID | Requirements | Owner | Expected | Kind | Evidence |
| --- | --- | --- | --- | --- | --- |
| A-AUT-01 | AUT-01, 03, IDN-02 | S02 | Local registration and sign-in where policy allows. Old hash parameters are upgraded | D E | |
| A-AUT-02 | AUT-07 | S02 | Federated sign-in with code and PKCE | E | |
| A-AUT-03 | AUT-07 | S02 | Wrong issuer, audience, signature, algorithm, or expiry: refused, no identity | U E | Table of tokens |
| A-AUT-04 | AUT-07 | S02 | Wrong, missing, used or foreign state, nonce, verifier, host or browser: refused | E | |
| A-AUT-05 | AUT-08 | S02 | Parallel callbacks: one identity, one session. A crash at each step can be repeated | R E | Fault points |
| A-AUT-06 | AUT-05, 06 | S02 | Recovery works once, ends sessions, does not satisfy MFA, and is void after another change | D E | |
| A-AUT-07 | AUT-12, 14 | S02 | A TOTP step, a recovery code and a passkey challenge work once | R | RFC 6238 vectors |
| A-AUT-08 | AUT-09, 10, IDN-02 | S02 | Equal email never links. A foreign provider account is refused. Two parallel removals leave one method | R E | |
| A-AUT-09 | AUT-11 | S02 | With the provider down, slow or with changed keys: other methods work, nothing is created | E | |
| A-AUT-10 | SES-02 | S02 | A changed password or factor ends the other sessions | E | |
| A-AUT-11 | SES-02, 03, 07 | S02, gateway, S35 | Idle, absolute, single and global sign-out; nobody ends sessions of others by this path. An open ticker does not extend idle time; the warning comes and renewal keeps the subscriptions, but gives no recent authentication and no longer absolute limit | U E | Injected clock |
| A-AUT-12 | SES-04 | S02 | (C2b) Rotation has one winner; late reuse ends the family; the early window is as stated | R | |
| A-AUT-13 | AUT-14 | S02 | Two parallel uses of each one-time thing: one works. Failed attempts and reuse are in the database after the refusal | R D | |
| A-AUT-14 | AUT-02 | S02 | Known and unknown names: same answer, and times whose difference is inside a stated bound | E | Distribution |
| A-AUT-15 | AUT-04, 03 | S02, gateway | During an attack on one name its owner signs in. Codes guessed from many sources after a right password meet the limit of 24 hours; meanwhile the owner signs in from a known browser and goes on in a live session. A password changed with a second factor clears it; repeated recovery by mail does not. Forty right renewals are no failure. A device cookie of another subject gives nothing. A flood at one brand stops neither another tenant, nor staff, nor signed-in people, and exhausts neither memory nor the audit | E | Load record |
| A-AUT-16 | SES-01, 05, GW-03, 04 | gateway, S02 | New handle at sign-in and step-up. Foreign origin, missing header or cookie of the other audience: refused, at sign-in as well. The provider callback works under `Strict` and is the only exception | E | |
| A-AUT-17 | AUT-13, 16 | S02 | Sensitive actions need recent authentication at the stated level. With a factor enrolled, a password alone neither signs in nor links nor changes a method | E | |
| A-AUT-18 | AUT-17 | S02 | A stranger registers a person's address first; the person verifies; nothing of the stranger works | E | |
| A-AUT-19 | AUT-15 | S02 | Lock, then recovery by the holder of the mailbox: usual answer, still locked. Also after a restore that lost a lock, an unlock with new methods or a disabling that a peer knows. Many locks by one person meet a limit and an alert | E L | |
| A-AUT-20 | AUT-03, 16 | S02 | Common passwords are refused. Each change of a method or link sends a notice to old and new address | U E | |

## Integrations and workloads

| ID | Requirements | Owner | Expected | Kind | Evidence |
| --- | --- | --- | --- | --- | --- |
| A-MCH-01 | INT-01, 02, 04 | S02 | Own credentials; the secret is shown once; two people create | D E | |
| A-MCH-02 | INT-01 | S02, S08 | Other book, tenant, product or operation: refused | E | |
| A-MCH-03 | WL-02, IDN-01 | all owners | A context for one service or audience is refused by every other | C | Matrix of services |
| A-MCH-04 | WL-02 | `delegated-context` | Each fault alone: signature, type, algorithm, key, issuer, audience, presenter, time, epoch, scope, two headers, size | U | Table of vectors |
| A-MCH-05 | INT-03 | S02 | Rotation overlaps and ends; expiry and revocation within the limit; the last use of a retired credential is visible | E | Measured time |
| A-MCH-06 | WL-02, 03, 05 | all owners | Directly at the service: credential alone, context alone, context from a caller that is not delegating, more than the ceiling: refused | E | |
| A-MCH-07 | WL-01, 06 | gates | No digest occurs at two nonfinancial targets. Financial configuration and dependencies are unchanged | G | Diff and check |
| A-MCH-08 | WL-02, 04 | S13, S14 | A context for S13 is useless at S14. A false originator grants nothing | E | |
| A-MCH-09 | WL-02 | S02, owners | Planned rotation without refusals. A removed key is refused within its limit. A context with a huge epoch leaves nothing behind that refuses the real S02. Every verifier reaches the key set | E | |
| A-MCH-10 | INT-01 | S08 | The provider and its sequence stay the same through the change | D E | Sequence before and after |

## Realtime

| ID | Requirements | Owner | Expected | Kind | Evidence |
| --- | --- | --- | --- | --- | --- |
| A-RT-01 | RT-01 | S35 | Two parallel redemptions: one connection | R | |
| A-RT-02 | RT-01 | S35, WS | Expired, foreign origin, other audience, ended session: refused | E | |
| A-RT-03 | RT-02 | S35, WS | A book without permission is refused and the others go on | E | |
| A-RT-04 | RT-02 | S35, WS | One trader follows A1 and A2 on one connection and nothing of A3 arrives | E | |
| A-RT-05 | RT-03 | S35, WS | A player gets nothing of another book, account or of staff | E | |
| A-RT-06 | RT-04, AZ-13 | S35, WS | Losing one book ends its subscriptions only, within 10 s at S35 and 13 s at the client | E | Distribution |
| A-RT-07 | RT-04, 07 | S35, WS | The end of a session stops data within 10 s at S35 and closes the connection within 13 s | E | Distribution |
| A-RT-08 | RT-05, GW-06 | S35, WS | S02 down: no ticket; staff data stops after 10 s, player prices after 30 s; no rush when it returns | E | |
| A-RT-09 | RT-05 | WS | Reconnect with a new ticket and snapshot; no gap; an old cursor grants nothing | E | |
| A-RT-10 | RT-06, GW-05 | WS | Quotas hold for each book. A slow reader does not hold up others. A command frame is refused | E | |

## Recovery

| ID | Requirements | Owner | Expected | Kind | Evidence |
| --- | --- | --- | --- | --- | --- |
| A-REC-01 | REC-02, 03 | S02 | A session, code, ticket and refresh token revoked after the backup do not work after the restore. Nor does any other | L | Drill log |
| A-REC-02 | REC-03 | S02 | A removed administrator has no authority. Grants wait for two people | L | |
| A-REC-03 | REC-03 | S01 | A book suspended after the backup is not open | L | |
| A-REC-04 | REC-03 | S03 | An account restricted after the backup is on hold. After the release the restriction **is missing**: shown and recorded (G-24), eligibility still never `PERMITTED`. No number is given twice. Erasures are applied again | L | |
| A-REC-05 | PA-03, REC-04 | S01, S02, S03 | A stop at each step of provisioning can be repeated and gives one result | R L | |
| A-REC-06 | REC-04 | all three | Unknown subject, book or realm: stays closed and is listed | L | |
| A-REC-07 | REC-05 | S01, S02, S03, S35 | Restore of S02 alone without a raised floor: refused by peers that saw later, also after S02 went on writing past their number, and until a declared recovery; S13 and S14 admit no change under a revived grant later than 37 s and no read later than 57 s. Timeouts, `503` and restarts raise no such alarm; a false one is cleared only by both offline keys. Restore of S01 alone: S02 denies everything with a tenant, and a book suspended since does not open. Restore of the whole cluster: **not** detected, shown and recorded. Contexts out of order are not refused | L | All outcomes recorded |
| A-REC-08 | REC-02 | all three | Floor missing or unreadable, or attestation not possible: closed | D L | |
| A-REC-09 | AZ-10, REC-06 | S02 | Bootstrap needs both keys, works once for an epoch, and raises an alert. One key, public keys changed by configuration, a statement for another epoch, environment, deployment or other people, used or expired: refused. A single replacement administrator needs no new epoch, and the subjects named in the statement are locked with it | D L | |
| A-REC-10 | REC-01 | all three | Restore of each database, followed by a new write under the runtime role | L | |

## Operation

| ID | Requirements | Owner | Expected | Kind | Evidence |
| --- | --- | --- | --- | --- | --- |
| A-OPS-01 | AUD-01, AZ-11 | S01, S02, S03 | Every change has a full record that the runtime role cannot alter | D | |
| A-OPS-02 | AUD-02 | all | Planted secrets appear in no log, fact, error, metric or trace | E | Search result |
| A-OPS-03 | AUD-03 | all | Labels come from a closed list | G | |
| A-OPS-04 | OPS-02, GW-01 | S01, S02, S03, gateways | Bodies and answers above the limit are refused at every endpoint; unlisted routes do not exist | C | |
| A-OPS-05 | OPS-01 | all | Every alert listed in the plan fires in its test, the one for clocks included; runbooks were followed once by a person other than the author | G L | |
| A-OPS-06 | OPS-01 | S01, S02, S03, gateways | No start without callers, TLS (outside the sandbox), floor or issuer, nor of the gateway with a `legacy` group outside the sandbox | D | One case each |
| A-OPS-07 | GW-06 | gateway | S02 slow or down over HTTP: denied with `AUTHORITY_UNAVAILABLE`, cached reads end after 5 s, nothing is extended, sign-out clears the browser | E | |

## Added by the owner mandate

| ID | Requirements | Owner | Expected | Kind | Evidence |
| --- | --- | --- | --- | --- | --- |
| A-BND-01 | F012-01 | `delegated-context`, owners | Another operation, key, path, query or body under a signed context is refused before admission; an identical repeat is answered by the receipt | U C E | Vectors |
| A-FNC-01 | F012-02 | S01, S14, S13 | No new publication of a blocked book later than 13 s after the commit: book, operator and tenant suspension, change of operator, partition, restart of S14, delayed, repeated and reordered pushes, epoch change, concurrent publication. An S01 outage of 12 s and of 2 min ends no rule and counts no attempt. Withdrawal always works; reactivation needs two tenant administrators; reports show live offers | R E | Measured time |
| A-PRT-01 | F012-03 | S02, S03 | No role, approval or recovery can release a compliance or protective restriction, end a case, or reopen a self-closed or protected account; the hold mark after a restore denies eligibility | U C | Catalogue dump, table of refusals |
| A-POL-01 | F012-04, 05 | S01 | Typed combination and history: publication races, future versions, withdrawal, past instants unchanged | U D R | Property tests |
| A-DIR-01 | F012-06 | S01 | Encoding vectors; late commits, pagination, interrupted reads and epoch change never skip a change | U D R | Vectors |
| A-CLK-01 | F012-07 | verifiers | A verifier with a clock difference above 2 s or without a measurement refuses contexts | U | |
| A-ACT-01 | F012-08 | S02 | Exports of two tenants share no staff identifier | E | |
| A-REC-11 | D012-14 | S02 | No Tenant Administrator grant, confirmation or attestation of a marked tenant without two usable ones or a valid statement; replay, expiry, wrong purpose, tenant, epoch, person or key refused; key registration and replacement rules | U D | |

## Regression

| ID | Expected | Evidence |
| --- | --- | --- |
| A-REG-01 | Sports, event and market catalogues work as in Spec 010 | `tests/catalog-e2e` |
| A-REG-02 | Pricing, feed and publication of odds work as in Spec 011 | the same |
| A-REG-03 | Main-line assignment and its recovery are unchanged | the same |
| A-REG-04 | Trading, locks, families, follow rules after takeover | the same, and A-STF-12, 25 |
| A-REG-05 | Live board and ticker, on the new sessions | A-RT and the browser drill |
| A-REG-06 | Financial kernel: no changed file, `infrastructure/platform` included, all tests pass | diff and `tests/financial-e2e` |
| A-REG-07 | Recovery admission unchanged | the same and `scripts/dr` drills |
| A-REG-08 | Architecture gate with new services, module and rules; no rule weakened | gate report |
| A-REG-09 | Local Quality Gate on the clean commit | gate evidence |
| A-REG-10 | Image Gate on the same commit | gate evidence |

Tests that are changed because behaviour changes on purpose (see the [inventory](evidence/c0-inventory.md#tests-that-pin-behaviour-which-this-spec-changes)) are listed with the reason in the evidence of their checkpoint.

## Parts by checkpoint

A row with several owners is proven in parts, written `A-ORG-02/S01`. A checkpoint is accepted with its parts. **The row passes only when all parts pass**, and the last
part runs again end to end.

| Checkpoint | Complete rows | Parts |
| --- | --- | --- |
| C1 | A-ORG-07, 08, 13 | S01 part of A-ORG-01, 02, 03, 05, 06, 11, 12, A-STF-09, A-REC-03, 08, 10; A-ORG-04, 09, 10 against a stub of S02 |
| C2 | A-AUT-01 to 10, 13, 14, 17, 18, 20 | S02 part of A-STF-11, A-AUT-11, 15, 16, 19, A-ORG-11, A-REC-01, 08, 10; bootstrap part of A-REC-09, before grants exist |
| C2b | A-AUT-12 | |
| C3 | A-ORG-04, 09, 10, 12; A-MCH-04; A-REC-09; A-STF-02 to 06, 08, 10, 11, 13, 14, 17, 18 | S02 part of A-ORG-02, 03, 05, 06, A-STF-01, 07, 09, 12, 19, 21, A-MCH-03, 09, A-REC-02, 07, A-PLY-06; S01 part of A-MCH-03, 06, A-REC-07 |
| C4 | A-PLY-01, 02, 03, 05, 06, 08 to 12, 14, 16 | S03 part of A-ORG-02, 03, A-STF-09, A-PLY-04, 15, A-MCH-03, 06, A-REC-04, 05, 07, 08, 10 |
| C5 | A-ORG-01, 05, 06, 11; A-STF-01, 07, 12, 15, 19, 20, 21, 23, 24, 25; A-PLY-04, 07, 13, 15; A-AUT-15, 16; A-OPS-07 | S13, S14 and S35 part of A-ORG-02, 03, A-STF-16, A-MCH-03, 06, 08, 09 |
| C5a | A-RT-01 to 10; A-AUT-11 | |
| C5b | A-STF-22 | S06, S07, S08, S10, S11 and S12 part of A-ORG-02, 03, A-STF-16, A-MCH-03, 06; S11 part of A-STF-09 |
| C6 | A-MCH-01, 02, 05, 07, 08, 10 | S08 part (integrations) of A-ORG-02, 03, A-MCH-03, 06 |
| C7 | A-REC-01 to 08, 10; A-OPS-01 to 06; A-REG-01 to 10; A-ORG-02, 03; A-STF-09, 16; A-AUT-19; A-MCH-03, 06, 09 | |

If D012-17 is refused, A-STF-22 and the parts of C5b do not apply and gap G-16 stays. A-REG is run in every checkpoint, as part of its gates.

## Count

13 organization, 25 staff, 16 player, 20 authentication, 10 machine, 10 realtime, 10 recovery, 7 operation, 10 regression: 121 rows. Passed: 0.
