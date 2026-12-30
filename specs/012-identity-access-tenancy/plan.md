# Spec 012 — Plan

Status: approved; all checkpoints authorized ([owner mandate](owner-mandate.md)). C2b deferred. Tasks: [tasks.md](tasks.md). Acceptance: [acceptance-matrix.md](acceptance-matrix.md).

## Shape

- S01, S02 and S03: single module `profile-native` services, as ADR-018 and the registry require, with the packages that S06 and S13 use.
  S01 and S03 use JPA for aggregates and JDBC for locks, facts and directory reads. S02 uses JdbcClient throughout.
- Databases `tenancy_policy`, `identity` and `player_account` in the existing nonfinancial PostgreSQL cluster, each with owner, runtime, backup and
  read-only roles by the existing script. S02 shares a cluster but no role or database. A cluster of its own is a production question.
- New modules `infrastructure/delegated-context` and `infrastructure/edge-authentication`. New network `identity` between S01, S02, S03, the gateway, S35 and **every service that verifies contexts**: S13, S14 and S08,
  and with C5b S06, S07, S10, S11 and S12. They need the key set of S02. No financial service is on it.
- Dependencies: S02 reads S01 and S03; S01 and S03 ask S02 for keys and for the authority of a requester; S03 reads S01. This is a circle, proposed (D012-4) and
  [described](contracts/README.md#context-map). Each service starts without the others.

## Order

The checkpoints of the request are kept. One thing moves: realtime follows the
gateway as a part of its own. The verifier of contexts is built in C3, when S02 begins to sign them and S01 takes the first commands of people. So C1 stands alone.

```mermaid
flowchart LR
  C0[C0 inventory] --> C1[C1 tenancy] --> C2[C2 identity] --> C3[C3 authorization] --> C4[C4 accounts]
  C3 --> C5[C5 gateway] --> C5a[C5a realtime] --> C6[C6 integration, workloads] --> C7[C7 recovery, closure]
  C4 --> C5
  C5 --> C5b[C5b staff catalogue routes] --> C7
  C2 -. only with a native client .-> C2b[C2b refresh families]
```

Recovery is not left to the end: epoch, closed mode, backup and restore of a service are built in the checkpoint that builds the service. C7 drills all of
them together.

## Checkpoints

Common entry: the one before is accepted, its evidence is recorded, and the owner said go. One exception: C1 needs only a part of C0 ([what C1 needs](#what-c1-needs)); the rest of C0 holds up C2. Common exit: both local gates pass on the clean commit, and the
specs, cards and runbooks are current. An acceptance row with several owners is proven in parts; which part belongs to which checkpoint is in the
[matrix](acceptance-matrix.md#parts-by-checkpoint). Common rollback: databases are new or changed only by additions, so an earlier image runs on the later schema.

| | C0 Inventory and approval | C1 Tenancy and policy |
| --- | --- | --- |
| Entry | This package | The decisions of [what C1 needs](#what-c1-needs) |
| Builds | Reading of standards (VG-1); check of libraries; prototype of verification thrown away after use | S01, directory, policies, domains with a synthetic resolver |
| Boundary | No production code | No human entry. Two people are two test callers, and the answer about a requester comes from a stub of S02; both exist in tests only. The deployed S01 has one temporary sandbox caller. No deployed book leaves `DRAFT` |
| Evidence | Updated notes and drafts | S01 parts of A-ORG and A-REC |
| Rollback | None needed | Remove the service; nobody depends on it |

| | C2 Human identity | C3 Authorization |
| --- | --- | --- |
| Entry | D012-2, 3, 4, 6, 7, 14, 21 | D012-4, 5 (delegating callers), 7, 20 |
| Builds | Subjects, methods, sessions, attempts, invitations, bootstrap, synthetic OIDC and mailbox | `delegated-context`; catalog, roles, grants, two-person changes, evaluation and signing, standing authority; witnesses; S01 takes human commands, and its activation is proven again with the real S02 |
| Boundary | A signed-in person has no authority | Nothing outside S01 and S02 accepts a context |
| Evidence | A-AUT parts of S02, except 12 | A-STF parts of S01 and S02; A-MCH-04 and 09 |
| Rollback | Remove the service | S01 closes its human commands; grants stay |

| | C4 Player account | C5 Gateway |
| --- | --- | --- |
| Entry | C3 | C4, D012-5 (edge hook), 16, 18, 22, 23; inventory of follow rules and families |
| Builds | S03, joining, restrictions, eligibility contract | Edge hook, routes, cookies, exchange; S14, S35 reads and S13 accept contexts; protective permissions; takedown; originator columns; standing authority and takeover in S13 |
| Boundary | No wallet, no permission to wager | One route group at a time: S14, then S35, then S13. S08 stays on its present credential |
| Evidence | A-PLY parts of S03 | Parts of gateway, S13, S14 and S35 in A-ORG, A-STF, A-PLY and A-AUT; A-REG |
| Rollback | Remove the service | Route group back to `legacy`, together with a client that sends the old token. Sandbox only ([limits](contracts/integration-workload.md#compatibility-and-cutover)). Columns stay |

| | C5a Realtime | C5b Staff catalogue routes |
| --- | --- | --- |
| Entry | C5 | C5, D012-17 |
| Builds | Session checks in S35, staff scopes for each subscription, protocol 1.1 | S06, S07, S08 (mapping), S10, S11 and S12 accept contexts; second approver for models |
| Boundary | Odds and board data only | Existing operations only |
| Evidence | A-RT | A-ORG-02, 03 and A-STF-09 for those services; A-STF-22; A-REG-01, 02 |
| Rollback | Previous images of both; additive columns; clients reconnect | As C5, for each service |

| | C6 Integration and workloads | C7 Recovery and closure |
| --- | --- | --- |
| Entry | C5a | C5a, C6, C5b or a decision to leave it out |
| Builds | Integration principals, S08 binding, separate credentials for each target, check of shared digests | Joint restore drill, removal of `operations`, `player` and shared digests, reviews, final gates |
| Boundary | Financial callers untouched | No approval of production |
| Evidence | A-MCH | A-REC, A-OPS, A-REG, final reviews |
| Rollback | The previous digest stays as second digest during the overlap | None to the old credentials. Faults are repaired forward, closed meanwhile |

## What C1 needs

C1 can be authorized alone. It builds S01 and nothing that signs in, signs or verifies a person.

| Decision | Part that C1 needs |
| --- | --- |
| D012-1 | All: lifting the suspension of functional expansion, for this spec |
| D012-2, ADR-001 | Only: a book refers to exactly one player realm of its tenant, and that is fixed after activation |
| D012-6, ADR-032 | Only: epoch, floor and closed mode, the row for S01, and the numbered, chained digest of the S01 directory with its call. Not the bootstrap, the witnesses that use the digest, or S02 |
| D012-9, ADR-008 part | All |
| D012-20 | Only: names and risk of `tenancy:*`, and which of them take two people |
| D012-12 | Optional. Without an answer the capital pool is left out |

Not needed for C1: every other decision, and ADR-010, ADR-011, ADR-029, ADR-030 and ADR-031. A yes to C1 decides none of them. C0 (T001 to T006) comes first; of it, only T001, T002 and the part of T003 about sources for S01 hold up C1.

A go for C1 also covers two things without a decision number: the contract [tenancy-policy](contracts/tenancy-policy.md) (policy levels, states, activation conditions, domain proof), and **one temporary sandbox caller** of S01 with an expiry date. That caller can prepare an organization, cannot be two people, and is removed in C3.

**If a later decision differs from the recommendation**, S01 changes little: another answer to D012-4 or D012-5 changes the adapter for people in C3; a platform-wide player realm would change the realm reference, which is why that part is asked now.

## Migration of existing services

| Service | Schema | Behaviour |
| --- | --- | --- |
| S13 | `originator_kind`, `originator_ref`, `decision_id`, `grant_version`, all nullable **columns**, on `trading_instruction`, `trading_transition`, `trading_lock`, `trading_follow_rule`, `trading_family_config` and `trading_line_profile`. New append-only tables `trading_responsibility` and `trading_suspension_history` (`trading_suspension` keeps no actor). A nullable `end_cause` for `AUTHORITY_WAIT` | Old rows keep null: "no person known". **Nothing new goes into the stored JSON**, because the older image refuses unknown fields and one such row would stop its whole pass. Rules and families that nobody took over stop at the end of the window, not in C7 (D012-18). The key of a command is checked against its originator. The author check becomes a three-valued check of the responsible person |
| S14 | The same on board, publication and offer changes | Checks by workload name stay. Key checked against the originator. Command for a whole book (D012-22) |
| S10, S12 | Attribution columns, nullable | Judge nothing by them |
| S35 | Subject, session identifier, origin, last check on `realtime_session`; a row for the witness of S02; the caller and credential digest become nullable, and are removed in a later release | Rows live five minutes. No data to convert |
| S08 | Table binding integration to provider | `providerId` stays |
| S06, S07, S11 | With C5b | |
| Financial services | none | none |

Expand, switch, remove: no column is removed in the release that stops writing it. Applied migrations are not edited. The facts of S13 get one optional field, `originatorRef`, for the
staff ticker and for suspensions. Every consumer is first released with a version that accepts it, and only then S13 writes it, by a setting that is turned off again before a rollback of a consumer. Facts of S14 get no new field. The feed that S35 reads from S13 follows the same rule, and S35 keeps the value in a nullable column outside its stored JSON. Tests run the previous images of S13 and S35 on rows that the new ones wrote.

**Cutover of one upstream.** (1) Deploy the service with both callers. (2) Confirm by metric that the new path works for a synthetic tenant. (3) Switch the route group
in the gateway together with the client. (4) Watch refusals for the agreed time. (5) Show by metric that the old caller is unused. (6) Remove its entry when the checkpoint is accepted. Step 3 can be reversed
until step 6, with the client. S13 needs more, because a rule gets a person only through the new route: before step 1 list the active follow rules **and families**; step 1 comes with a setting that keeps the old author check for rules without an
person; after step 3 traders review and [take over](contracts/delegated-context.md#taking-over-rules-and-families) in a planned window, away from matches; then the setting is turned off, and what nobody took over gets the entry `CONFIRMATION_NEEDED` and stops. The setting is removed with step 6. During the window prices go on as before. The window should last a day, so that
follow rules (24 h at most) run out by themselves; what remains are families of current events.

**Data written between cutover and rollback** names a person. After going back, S13 would check authors of new rules against configured callers and find none, so these rules stop. The opposite is dangerous: the older image does not know `trading_responsibility`, so **old rules in
`NEEDS_CONFIRMATION` would run again** under their old author. Before a rollback the new image therefore stops them for good with the existing stop command, given by the old caller that stays configured until step 6, so that it also works when S02 is what failed. The rollback script refuses to go on while one is left. Both are in the
rollback runbook.

## Runbooks

To be written in the checkpoint that builds the subject: provision a tenant and a book (with the probe of each service before the scope rollout is attested, and the window for the restart);
suspend and reopen (board off first); lock an identity; stop a staff member at night; end of shift and handover of rules; compromised staff account; compromised integration credential; **compromised
gateway** (end all sessions, renew the credentials of everyone who signed in, replace integration secrets issued in that time); rotation of the signing key and of workload credentials; S02 or S01 unavailable
(what stays live and how long, when to take a book down and whom to call, then: which prices come back by themselves, and which have to be given again); Google unavailable; declared restore, with its order for a match day; fewer than two administrators; cutover and rollback of an upstream.

## Observability

- Metrics: sign-ins by method and outcome; attempts limited; hash queue; evaluations by outcome and reason code; time of an evaluation; age of the directory; age of checks of realtime
  sessions; time from revocation to closed connection; refresh reuse; contexts refused by reason at each owner; shared or old credentials used; two-person changes waiting; epoch below floor;
  difference between clocks, taken from `iat` and the time of S02 in its key set answer; rules and families paused or waiting for confirmation, by reason and age.
- Labels: service, method, outcome, reason code, audience. Never subject, tenant, book, address or email.
- Dashboards: Identity, Authorization, Tenancy. Alerts: rise of failures, any epoch below the floor, bootstrap or replacement statement used, revocation above its limit, old credential used after cutover, credential
  close to expiry; administrator granted, locked or reset; takedown credential used; witness found a difference; name servers of a domain changed; domain without answer; many locks or restrictions by one person; self-protection waiting for an officer; clocks more than 2 s apart.
  Two have a fixed threshold, because a desk must act on them: **S02 or S01 without answer for 10 s**, and **automatic pricing paused in `UNKNOWN` for 10 s**. Both need a receiver that reaches the desk, which does not exist today and is a condition for the end of C5. The others are chosen from measurements in C7.
- By tenant, numbers come from the audit store through the API, not from metric labels.

## Test approach

Unit tests of domain rules; repository tests on PostgreSQL with the runtime role; races with barriers and not sleeps; contract tests against OpenAPI and schemas; end-to-end tests in a **new module
`tests/identity-e2e`**, so that the approved suites stay as they are; browser rules tested with an HTTP client that keeps cookies. The clock is injected. Synthetic OIDC provider, DNS and
mailbox are test and sandbox components and never part of a production image. Every refusal test also shows that nothing was written, and every limit test records the measured time.

## Main risks of the plan

| Risk | Answer |
| --- | --- |
| Size: three services, two gateways and eight services touched | Each checkpoint ends in a usable, reversible state. C1 to C4 change no existing service |
| S02 as a single point of failure | Accepted in the sandbox; redundancy is a release condition |
| Spring Security pieces do not work without its filter chain | First task of C2; if so, back to the owner |
| Frontend contracts change (cookies, scope header, close codes) | Agree with the frontend before C5; that repository is not changed here |
| Traders lose automatic prices at cutover | Inventory, takeover in bulk within a window, and a rehearsal before the switch |
