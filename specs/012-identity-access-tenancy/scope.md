# Spec 012 — Identity, Access and Tenancy Governance: scope

Status: **approved for implementation** by the [owner mandate](owner-mandate.md) of 2026-12-30, with the corrections of
[design closure](design-closure.md). Sandbox and synthetic data are the only target; G3 and G6 stay open.

## Objective

Turn a sportsbook engine that knows only workload credentials into a platform with several tenants, operators, books
and brands, where people are identified as people, act with bounded authority in explicit scopes, and hold independent
commercial accounts in each book.

Baseline: main at `b7dae8515de9cab45b02f0fbe6dc29e128931153`
([verified](evidence/c0-baseline.md)). Current authentication: [inventory](evidence/c0-inventory.md).

## In scope

| Deployable | Change | Profile | Persistence |
| --- | --- | --- | --- |
| S01 tenancy-policy | New | Moderate DDD + Hexagonal | ORM-first/hybrid (ADR-027) |
| S02 identity | New | Moderate DDD + Hexagonal | JdbcClient |
| S03 player-account | New | Moderate DDD + Hexagonal | ORM-first/hybrid (ADR-027) |
| api-gateway | Bounded evolution | Infrastructure-oriented | Stateless |
| websocket-gateway | Bounded evolution | Infrastructure-oriented | Stateless |
| S35 experience-query | Session authority replaced; staff scopes for each subscription | unchanged | unchanged |
| S13 trading-operations, S14 market-publication, S08 sports-feed-adapter | Accept a delegated context; record the human originator; separate names for protective actions (S13, S14) | unchanged | additive migrations |
| S12 pricing-engine, S10 market-catalog | Record the originator as attribution only | unchanged | additive migrations |

Two new shared modules are proposed: `infrastructure/delegated-context` ([ADR-030](adr-proposals/ADR-030-sessions-and-delegated-context.md)) and `infrastructure/edge-authentication`, used by the API gateway only
([ADR-031](adr-proposals/ADR-031-workload-and-integration-trust.md)). `infrastructure/platform`, which financial services link, is not to be changed.

## Out of scope

- Wallet, Ledger, Transactions, Reconciliation and Recovery Control: no code, schema, contract or configuration change.
- Wager acceptance, settlement, limits, risk, promotions, cashier, PSP and casino integrations.
- KYC/AML and responsible-gaming domains (S04, S05). Only the contracts by which their answers are asked are defined.
- Agent hierarchy, commissions, balances and credit. Only the future owner and the references are identified.
- Kafka activation, a new broker, cache, database engine, runtime or external identity product.
- S06, S07 and S11 beyond what [D012-17](#pending-owner-decisions) would add.
- EBENYRA-FRONTEND, hosted CI/CD, production approval, Spec 013.

## Rules that every part of this package keeps

1. A tenant, an operator, a book, a brand and a capital pool are five different things.
2. An identity is not a player account. A session is not eligibility.
3. Every mutation names one scope: one book, or one tenant where the data belongs to the tenant. Nothing fans out.
4. Organization identifiers in a request are claims. Only a decision of S02 about them has effect.
5. Every owner authorizes its own operations again. A gateway decides no business matter.
6. What is unknown, missing, stale or unavailable is denied.
7. No administrator bypasses a financial, regulatory, protective, recovery or approval rule.

## Points where the request could not be met as written

They were found while designing and are stated here so that they are not discovered later.

| # | Request | Finding | Treatment |
| --- | --- | --- | --- |
| 1 | Replace the actor by the person | `Caller.name()` is also a protocol identity: S14 accepts some commands only from the name `trading-operations`, S08 binds a provider to it, and S13 re-checks the stored author of a follow rule against configured callers, inside a transaction | The workload name stays. The person is a separate, additional identity ([delegated context](contracts/delegated-context.md)) |
| 2 | Every mutation targets one book | S06, **S07 and S10** authorize one book and then change data of the whole tenant: their tables have no book. A trader of one book can cancel a match for all | Permissions declare a scope kind, `BOOK` or `TENANT`; events, markets and catalogue are `TENANT` ([permissions](contracts/permissions.md)) |
| 3 | A tenant-wide grant covers future books | True for people. Workload scopes are static lists in each service, so a new book is unreachable until they are extended | The rollout of workload scopes is a condition of book activation |
| 4 | A suspended book blocks outflows (D01) | The financial services do not know a book state and may not be changed | Recorded as a proposed release blocker ([gaps](remaining-gaps.md)) |
| 5 | A restore never resurrects a revocation | A revocation lost with the restored data leaves no trace in that data | Everything restored is distrusted and re-attested; an undeclared restore is detected only in stated cases ([ADR-032](adr-proposals/ADR-032-identity-recovery.md)) |
| 6 | One account per player and book | The key is per identity. One person with two identities in a realm can hold two accounts | Stated; matching persons belongs to S04 |
| 7 | Password recovery and email verification | No delivery channel exists or is approved (S34 is design only) | [D012-10](#pending-owner-decisions); a synthetic mailbox in the sandbox |
| 8 | Tenant administrators govern their staff | One staff identity may work for several tenants. A tenant that could lock or reset the identity could take it over in the others | Tenants govern authority in the tenant; only the platform governs the staff identity |
| 9 | Independent services | A two-person change days later needs to know whether the requester is still authorized, and only S02 knows, while S02 needs the directory of S01 | A circle of services is proposed and [described](contracts/README.md#context-map); decided with D012-4 |

## Decisions as they were put

All are decided; the outcome and its refinements are in the [owner mandate](owner-mandate.md), which holds over this table.

| Id | Decision | Recommended | Main alternatives and their cost | Blocks |
| --- | --- | --- | --- | --- |
| D012-1 | Lift the suspension of functional expansion (`CLAUDE.md`) for this spec | Yes, recorded for Spec 012 only | Keep suspended: nothing starts | C1 |
| D012-2 | Player identity realm ([ADR-001](adr-proposals/ADR-001-identity-realms-and-privacy.md)) | One player realm per tenant by default, a separate realm allowed for a group of books; staff in one platform realm | Platform-wide player realm: one login everywhere, but links people across licensees. Realm per book: strongest separation, but breaks "one identity, several books" | C1 (a book refers to one realm of its tenant, fixed after activation), C2 |
| D012-3 | Authentication technology ([ADR-029](adr-proposals/ADR-029-authentication-technology.md)) | S02 built on Spring Security components; Argon2id (adds BouncyCastle); passkeys and TOTP | External identity product (new infrastructure); JDK-only PBKDF2 (no new library, weaker against GPUs) | C2 |
| D012-4 | Sessions and tokens ([ADR-030](adr-proposals/ADR-030-sessions-and-delegated-context.md)) | Opaque handles outside, short signed context inside, and the circle of S01, S02 and S03 that follows | JWT to the client (revocation waits for expiry); introspection by every service (no circle for keys, but S02 is asked by all) | C2, C3, C5 |
| D012-5 | Workload and integration trust, a new edge authentication hook, and the architecture rule for it ([ADR-031](adr-proposals/ADR-031-workload-and-integration-trust.md)) | Approve; keep `ServiceAuthFilter` everywhere else | Exempt paths from `ServiceAuthFilter`: weakens a pinned rule | C3 (delegating callers), C5, C6 |
| D012-6 | Identity recovery and its cost ([ADR-032](adr-proposals/ADR-032-identity-recovery.md)) | Accept forced sign-out, credential reset and re-attestation of staff grants after any declared restore | A revocation journal in another failure domain: narrower impact, new infrastructure | C1 (epoch of S01), C2 |
| D012-7 | Freshness limits and lifetimes ([ADR-010, part](adr-proposals/ADR-010-authorization-freshness.md)) | The values listed there; staff idle 15 min with renewal by one factor, 8 h in all | Shorter: more load on S02. Longer: slower revocation. A longer idle time for a trading room: fewer interruptions, more risk at an open desk | C2, C3 |
| D012-8 | Privacy and retention ([ADR-011, part](adr-proposals/ADR-011-identity-data-retention.md)) | Approve the classification; periods stay unset until counsel advises | Inventing periods: rejected | Any real person's data |
| D012-9 | Tenant isolation ([ADR-008, part](adr-proposals/ADR-008-tenant-isolation.md)) | Shared deployment, logical isolation, with a path to a dedicated deployment | Database per tenant now | C1 |
| D012-10 | Delivery channel for verification and recovery | Port plus synthetic mailbox now; select a provider before real people | Selecting a vendor now | Real people only |
| D012-11 | Opening a wallet when an account opens | Defer. Wallet already accepts `wallet:open` from `player-account`, but the currency policy is undecided and each new book needs a Wallet configuration change | Include as a persisted step in S03 after the owner confirms that per-book Wallet configuration is allowed | None |
| D012-12 | Capital pool | Identifier, owner tenant and book references only, with no financial meaning | Leave it out until finance defines it; nothing else depends on it | C1, only for this record; without an answer C1 is built without it |
| D012-13 | Suspended book and money. D01 says that suspension blocks "relevant new tickets/outflows"; it does not say which outflows, and existing obligations are another matter | Register RB-16. The owner states, for each reason of a suspension (fault, regulator, fraud, closing), whether these go on: settlement of accepted bets, refunds, withdrawals already requested, new withdrawals. Until then nothing is blocked and **no document may be read as permission to hold back what is owed** | One rule for all reasons: simple, but would either let suspicious money out or trap due money. Changing the financial services now: not authorized | Real funds |
| D012-14 | First administrators and loss of administrators | Bootstrap authorized by two offline keys of two people; recovery of a tenant with fewer than two usable administrators by two platform staff, time-limited, who may also remove a hostile last administrator. **Two platform staff could thereby take over a tenant**: visible and notified, not prevented (R-16). The owner names who at the platform can be reached at night, and how fast | Recovery only with a contact of the tenant who agrees: safer against the platform, stuck if nobody is left; a standing break-glass account; one operator of the host, who then alone controls everything | C2 |
| D012-15 | Native (non-browser) clients | Design now, build refresh-token families only when such a client is approved | Build in C2 without a client to test it | Slice C2b |
| D012-16 | Anonymous market browsing | Off by default; allowed for a book by policy | Always on; never | C5 |
| D012-17 | Staff routes for the manual catalogue, events, markets, pricing policy, models and **feed mapping**, and a second approver for models | Add as an explicit route group (slice C5b). Today only an internal shared credential can do this work, and S11 lets the author of a model approve it. **Covering an already approved model for a new revision of an event takes one person** (`models:cover`), because each kick-off needs it. This holds only while the distribution is unchanged: a changed one needs two people, in play as well | Two people for each cover: safer, but alternate lines in play need two on shift. Leave to a later spec: manual operation keeps depending on a shared credential | C7 removal of `operations` |
| D012-18 | Follow rules **and derivative families** written by the shared `operations` credential | In a planned window named traders review them in bulk and [take them over](contracts/delegated-context.md#taking-over-rules-and-families). Settings, version, history and original author stay. What nobody took over stops at the end of the window and its offers lapse. Taking over later gives back authority; a lapsed price may need new input or a price by hand. Follow rules live 24 h at most, so mostly families are concerned | Write them again: no new table, but on a match day slow, and each retyped value can change the meaning. Let them all lapse: simplest, automatic prices are missing until rewritten. Assign a person by script: rejected, it invents authorship | C5 |
| D012-19 | Owner of the agent hierarchy | S03 owns assignment of accounts to agents; the hierarchy itself is a later spec | S02 as owner: mixes authority with commerce | None |
| D012-20 | Role templates, permission risk classes and the list of actions with two people | The [proposed matrix](contracts/permissions.md), with the protective names, a passkey for critical actions, and both books needed for a rule that follows another book. **Events and markets have tenant scope**, held by an Event Desk role. Support may place a protective restriction alone; two support supervisors unlock players. Three consequences to accept: (a) a dismissed trader with the Event Desk role is stopped at night only by a shift lead of all books with the narrow `identity:restriction.desk`, a tenant administrator or the platform; (b) **one mistaken suspension closes a book until two tenant administrators reopen it**, and its rules need takeover; (c) the platform may be the second person only for staff grants and staff restrictions, so a tenant with one protective officer can release no player. The owner also says whether a book may open to players without two such officers | (b) Two operator administrators may also **reopen** their own books: faster, but the side that caused a suspension could end it. (a) No such permission: a tenant administrator must then be on call at night. Events and markets at book scope, as the code checks today: fewer roles, but a trader of one book acts for every book and operator of the tenant. Only officers may protect: fewer mistakes, but a player who calls at night waits. Any other matrix. Reading alone in the followed book: easier, but shows and uses prices of a book in which the trader may not act | C1 (S01 part), C3 |
| D012-21 | Google client and callback addresses for custom domains | One client registration for each tenant, one exact callback for each verified domain | One central callback host with a handoff to the brand domain: fewer registrations, a further token to protect | C2 |
| D012-22 | Taking off the board when S02 or S01 is down | A credential at S14 that can only read the board and take down, internal, one for each tenant and named holder, valid for the incident and replaced after it, with an alert; and a command for a whole book. The owner names the holders, how a desk reaches them and how fast they must act | None: a wrong price stands until it lapses, about 70 s after S02 falls silent, or 310 s with the largest validity. A wider emergency credential: rejected | C5 |
| D012-23 | Automatic rules while their author is signed out | Allow, as today, with a list for the handover and takeover by the next shift. A follow rule lives 24 h at most; **a family has no end** and works until it is stopped or its event is over. After a takeover a lapsed price may need new input | Set a limit for families too: forgotten ones end, but long pre-match lines need renewal. Stop at sign-out: safer, but every end of a shift stops prices | C5 |

## Approval

Given in the [owner mandate](owner-mandate.md). Checkpoints run one after the other without a further go.
