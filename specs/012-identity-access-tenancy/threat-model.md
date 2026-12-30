# Spec 012 — Threat model

Status: approved design analysis; [design closure](design-closure.md) adds request binding (F012-01), the publication fence
(F012-02), removal of protective release (F012-03) and tenant actor references (F012-08, which closes R-17). No control below exists yet and no test has run. Trust boundaries TB1 to TB3 are drawn in
[gateway-realtime](contracts/gateway-realtime.md#trust-boundaries). TB4 is the boundary between services and their databases, TB5 the host and
its operators, TB6 Google, DNS and mail.

## What is protected

Authority to change prices, boards, policies and accounts; the separation of tenants and books; sign-in of people; personal data; protective
restrictions; the evidence of who did what. Money is not reachable from here, and must stay so.

## Assumptions

TLS outside the sandbox. Hosts and containers are not compromised unless a threat says so. Clocks differ by at most 2 s; S02 and owners alert on more.
PostgreSQL enforces roles. The domain owner controls their DNS.

## Threats

"Fails" says what happens when the control cannot decide. "Release" names what must be closed before real use.

### Isolation

| | TH-01 Cross-tenant access | TH-02 Cross-book access | TH-03 Cross-account access |
| --- | --- | --- | --- |
| Boundary | TB1, TB3 | TB1, TB3 | TB1 |
| Needs | A valid account in one tenant and an identifier of another | A grant in one book; today also any command on events or markets, which reaches all books | A player session |
| Prevents | S02 joins book to tenant; one scope in a context; composite keys; scope argument in repositories | Grant evaluated for each book; body compared with context; what belongs to the tenant needs tenant scope | Account comes from S02 and S03, never from the request |
| Detects | Refusals by reason; audit of scope mismatch | the same | the same |
| Fails | 404, nothing written | 403 or 404 | 404 |
| Tests | A-ORG-01, 02 | A-ORG-03, A-STF-02, 22 | A-PLY-04 |
| Residual | A faulty query in one service (R-03) | A person with many books picks the wrong one: scope is always explicit, screens must show it | One person with two subjects (G-08) |
| Release | Independent penetration test | same | same |

| | TH-20 Book context manipulation | TH-06 Staff and player audiences mixed up |
| --- | --- | --- |
| Boundary | TB1 | TB1 |
| Needs | Changing host, scope header, query or body | A player session at a staff path, or both cookies |
| Prevents | Host from verified bindings; session bound to its host; header is a request; query, body and context must agree | Separate realms, hosts, cookies and catalog audiences; the audience is checked at S02 and by the owner's ceiling |
| Detects | Audit of mismatch | Refusals by audience |
| Fails | Refused | 401 |
| Tests | A-PLY-07, A-ORG-02, 11 | A-AUT-16, A-MCH-03 |
| Residual | A lost domain, until the next proof (R-06) | None known |
| Release | Domain monitoring | |

### Authority

| | TH-04 Privilege escalation | TH-05 Unauthorized delegation | TH-23 Administrative abuse |
| --- | --- | --- | --- |
| Boundary | TB1, TB3 | TB1 | TB1, TB5 |
| Needs | An administrator with partial rights | the same | A dishonest or compromised administrator |
| Prevents | No self-grant; versions of roles do not widen grants; unknown permission denied | Give only what is held as delegable, in scope and validity | Two people for critical actions, for giving what counts toward them, and for leaving a tenant with fewer than two administrators; platform staff hold nothing in a tenant without a visible, limited grant, except a decision about staff grants and staff restrictions that nobody else can make; open invitations judged again |
| Detects | Audit; alert on administrator grants | Review list | Audit visible to the tenant; alert on bootstrap |
| Fails | Refused | Refused | Refused |
| Tests | A-STF-06, 24 | A-STF-05, 11, 14 | A-STF-05, 08, 09, 10, 18, 21 |
| Residual | A wrong catalog attribute (reviewed as code) | Giver later loses authority; grant remains until review | Two people acting together; two subjects of one person (R-04); two platform staff (R-16) |
| Release | Review of the catalog | | Process for identity of staff |

| | TH-18 Stale permissions | TH-19 Concurrent revocation | TH-21 Confused deputy |
| --- | --- | --- | --- |
| Boundary | TB3 | TB3 | TB3 |
| Needs | A revoked person who still acts | Exact timing | A service that acts for others |
| Prevents | Lifetimes; live evaluation; standing authority | Order by commit at S02; approval checks both people at execution | One audience and presenter; ceiling; no forwarding; attribution without authority |
| Detects | Measured age and revocation time | Audit of decision and admission | Contexts refused by reason |
| Fails | Denied when too old | One of two stated results | 401 |
| Tests | A-STF-07, 12, 23, A-RT-06 | A-STF-07, 09 | A-MCH-04, 06, 08 |
| Residual | Up to 12 s for changes (R-01), more if clocks differ by more than 2 s | Admitted work completes | A compromised S13 can publish within its own rights and lie about the originator (R-05) |
| Release | Measured limits | | |

| | TH-27 One tenant takes over staff of another |
| --- | --- |
| Boundary | TB1 |
| Needs | Two administrators of a tenant, and a person who also works elsewhere; often control of the person's company mailbox |
| Prevents | Subjects of staff belong to the platform: lock, reset and enabling are out of reach of a tenant; enrolment code outside the mailbox; other tenants confirm their grants again; invitations look the same |
| Detects | Audit and alert on resets |
| Fails | Refused |
| Tests | A-STF-17 |
| Residual | Two platform administrators are deceived (R-07) |
| Release | Procedure to verify a person |

### Machines

| | TH-07 Integration impersonation | TH-08 Workload impersonation |
| --- | --- | --- |
| Boundary | TB2 | TB3 |
| Needs | A stolen integration secret | A workload token, or a place in the network |
| Prevents | Own credential, scope, expiry, limits; no human paths | One token for each pair; explicit scopes; digests only; contexts bound to the presenter |
| Detects | Last use of each credential | Old or unknown credential refused, alert |
| Fails | 401 | 401 |
| Tests | A-MCH-01, 02, 05 | A-MCH-06, 07 |
| Residual | Bearer secret: use until revoked | The same; financial pair shares a token today (G-12) |
| Release | Secret handover to partners | TLS; production secrets (ADR-016) |

### Sign-in and sessions

| | TH-09 Account takeover | TH-10 Credential stuffing | TH-11 Enumeration |
| --- | --- | --- | --- |
| Boundary | TB1, TB6 | TB1 | TB1 |
| Needs | Password, mailbox or provider account of the person | Lists of leaked passwords | Many requests |
| Prevents | MFA for staff; an enrolled factor is always needed; recovery never replaces MFA nor lifts a lock; nothing set before verification counts; notice of changes | Limits by subject and source, by realm and in total; common passwords refused; MFA | Equal answers and work; opaque identifiers |
| Detects | Notice to the person; audit of changes | Failures by method; alert | Limited requests |
| Fails | Locked by support | Delay | Same answer |
| Tests | A-AUT-06, 08, 10, 17 to 20 | A-AUT-15, 20 | A-AUT-14 |
| Residual | Players without MFA; support deceived (R-07) | Slow, spread attempts | Small differences in time; the notice reaches the owner only |
| Release | Mail provider; support procedure | Edge protection against floods | |

| | TH-12 Session fixation | TH-13 Session hijacking | TH-14 Refresh replay |
| --- | --- | --- | --- |
| Boundary | TB1 | TB1 | TB1 |
| Needs | Setting a cookie before sign-in | Theft of the handle, or script in the page | Theft of a refresh token |
| Prevents | New handle at sign-in and step-up; `__Host-` | `HttpOnly`, TLS, idle and absolute limits, recent authentication for sensitive work | Rotation, family, digests (C2b) |
| Detects | Old handle refused | Session list for the person | Reuse metric and alert |
| Fails | 401 | 401 after revocation | Family revoked |
| Tests | A-AUT-16 | A-AUT-11, 17 | A-AUT-12 |
| Residual | None known | Script in the page can act while it is open (frontend, R-08) | The 10 s window: a thief may hold a working token until the real client refreshes |
| Release | | Content policy of the frontend | Native client approval |

| | TH-15 Federation linking attack |
| --- | --- |
| Boundary | TB1, TB6 |
| Needs | A provider account with the victim's email, or a victim led to the attacker's callback |
| Prevents | Key is issuer and subject; no link by email; state bound to browser, host, session and purpose; nonce; PKCE; recent authentication |
| Detects | Notice to the person; audit |
| Fails | Refused, nothing created |
| Tests | A-AUT-03, 04, 05, 08 |
| Residual | A compromised provider account signs in as its owner |
| Release | Real client set up and tested outside the gates |

### Realtime

| | TH-16 Ticket replay | TH-17 Unauthorized subscription |
| --- | --- | --- |
| Boundary | TB1 | TB1, TB3 |
| Needs | A ticket seen in a log or by another page | A valid connection |
| Prevents | Once, 30 s, origin, audience, digest | Each subscription judged; resource and audience in S35; books checked again every 2 s |
| Detects | Second use counted | Refusals; time to close |
| Fails | Handshake refused | Subscription refused; data stops at the limit |
| Tests | A-RT-01, 02 | A-RT-03 to 08 |
| Residual | None known | Up to 13 s of staff data at the client, 33 s of public prices |
| Release | | Measured limits |

### Operation

| | TH-22 Secret exposure | TH-24 Denial of service on sign-in | TH-25 Misconfiguration |
| --- | --- | --- | --- |
| Boundary | TB4, TB5 | TB1 | TB5 |
| Needs | Logs, backups, images, repository | Many expensive requests | A deployment error |
| Prevents | Digests; no secret in facts, logs or `toString`; key outside the database; scans | Limits before the hash; fixed hash capacity; separate places for staff and players | Refuse to start without callers, TLS, floor, issuer; route list closed; rule on edge hook; check of shared digests |
| Detects | Test that searches output for planted secrets | Hash queue; limited requests | Start failure; metrics of old credentials |
| Fails | Rotation | 503; signed-in people continue | No start |
| Tests | A-OPS-02, A-MCH-01 | A-AUT-15, A-OPS-04 | A-MCH-07, A-REG-08, A-OPS-06 |
| Residual | Who reads a backup reads personal data and can test passwords | A large flood needs protection in front of the platform | Wrong but valid values |
| Release | Encrypted backups; key custody | Network protection; more instances | Review of production configuration |

| | TH-26 Revoked rights restored |
| --- | --- |
| Boundary | TB4, TB5 |
| Needs | A restore of S01, S02 or S03 |
| Prevents | Epoch floor, closed mode, distrust of everything restored, two-person attestation, import of security facts from peers |
| Detects | Peers that saw a later change; S01 then stops answering S02 |
| Fails | Closed |
| Tests | A-REC-01 to 10, A-AUT-19 |
| Residual | Undeclared restore in the cases listed in [ADR-032](adr-proposals/ADR-032-identity-recovery.md) (R-09); lost protective restrictions (R-14) |
| Release | Production procedure, key custody, tested times |

## Residual risks to be accepted by the owner

| Id | Risk |
| --- | --- |
| R-01 | Revocation takes up to 12 s for changes and 32 s for reads at worst; the suspension of a book 17 s and 37 s. These are times to the last admission and assume clocks at most 2 s apart. Admitted work ends later, and a resumed instruction of a person can open an offer in a suspended book if it was not taken off the board. Open offers live until their validity ends |
| R-02 | A compromised API gateway sees passwords, TOTP codes, recovery tokens, handles and newly shown integration secrets that pass through it. It can act as anyone who uses it, within its ceilings, satisfy a two-person rule if both people use it, and keep access after it was cleaned until those credentials are replaced. Passkeys resist this. It cannot sign contexts or reach financial services |
| R-03 | Logical isolation depends on correct code in each service |
| R-04 | Two subjects are not proof of two people. One person alone cannot create both, but two dishonest people can create more |
| R-05 | Attribution by S13 is a statement of S13 |
| R-06 | Whoever controls the DNS of a brand controls its sign-in page and receives its cookies until the next proof fails: up to two hours if the DNS keeps silent on purpose, and up to 6 hours if our own resolvers fail at the same time. What was typed there stays known |
| R-07 | Support staff can be deceived. Factor reset needs two of them |
| R-08 | Script injected into the frontend acts with the person's session |
| R-09 | An undeclared restore of the whole cluster is not seen, because the witnesses go back with it (RB-17) |
| R-10 | S02 is a single point of failure until it is redundant, and its signing key can create any context: a stolen key gives all nonfinancial authority until it is replaced |
| R-11 | A takedown credential exists that works without S02. Whoever steals it can stop business in the books of one tenant until it is replaced, and nothing else. S14 sees its name and not a proven person |
| R-12 | Rules publish while the responsible person is signed out: follow rules for up to 24 h, families without a limit in time (D012-23) |
| R-13 | Whoever fully controls the host can run another image, replace the signing key or write to the databases. The two offline keys do not stop that (RB-17) |
| R-14 | A restore of S03 loses protective restrictions placed after the backup, and nobody can list them (G-24). Harmless only while no eligibility answer is `PERMITTED` |
| R-15 | When S02 falls silent, old prices stay live for about 70 s, or 310 s with the largest validity, in rare cases about a minute longer, and only the takedown credential can remove them |
| R-16 | Two platform staff acting together can lock the administrators of a tenant, start a recovery and appoint others. It is limited, notified and recorded, and not prevented (D012-14) |
| R-17 | Closed by F012-08: tenants see only their own actor references |
| R-18 | A dismissed trader with the Event Desk role can change events for the whole tenant until someone with tenant-wide power acts (D012-20) |

## Conclusions

1. The largest present weakness is not a missing login. It is one shared staff credential that is valid in ten deployables (F2).
2. The design moves the greatest trust to S02. This is acceptable only with redundancy, key custody and review before production.
3. Three limits are properties and not defects to be fixed later: revocation takes seconds, lost revocations cannot be known, and two accounts are not two people.
4. Financial services gain no new caller. A stolen context has no value there.
