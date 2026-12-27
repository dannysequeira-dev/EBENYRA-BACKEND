# Spec 011 — Odds Management, Pricing and Realtime Distribution: scope

Status: proposed for explicit owner approval by the accompanying execution prompt.
Revision 1 — 2026-12-24. Development, isolated sandbox and synthetic data only.
This is an executable implementation slice, not a design-only handoff or a release approval.

## Objective

On the merged Spec 010 foundation, an authorized trader or authenticated
third-party odds adapter can change prices on a defined event and its markets.
The server calculates and validates coherent prices and covered derivatives within
versioned mathematical and commercial limits. Every change is attributable,
versioned and auditable. A book can put a scheduled or live event on/off its board.
The player-facing read API and actual WebSocket transport deliver navigation,
competition-filtered boards, prices, availability and safe reconnect/replay.
No actual bets, money, observed match facts, score, clock or results are implemented.

Baseline: main after PR #11, squash commit
`e84cb3a009947deabb3b7116df23855ca9a008bb`. The PR head
`77b7b4002f821cd533e70ebd090725efdd5304f5` was reported checked with both gates
passing and the owner confirms merging. Verify actual tree equality and evidence
locally. Do not invent logs or restart Spec 010 unnecessarily.

## Authorized deployables

| ID | Service | Profile (ADR-018/026) | Persistence |
| --- | --- | --- | --- |
| S08 | sports-feed-adapter (odds only) | Functional core / adapters | JdbcClient |
| S11 | probability-model | Functional core / adapters | JdbcClient |
| S12 | pricing-engine | Rich DDD, physically modular hexagonal | JdbcClient |
| S13 | trading-operations | Moderate DDD / hexagonal | JdbcClient |
| S14 | market-publication | Simplified CQRS / orchestration | JdbcClient |
| S35 | experience-query (sports only) | Simplified CQRS / orchestration | JdbcClient |
| Gateway | api-gateway | Stateless infrastructure / routing | None |
| Gateway | websocket-gateway | Stateless infrastructure / transport | None |

All applications follow ADR-013: Java 25, Spring Boot 4.1.3, Maven.
The six persistent services own six private logical PostgreSQL 18 databases,
separate migration and application credentials, grants, backup and restore.
No shared tables, cross-service entity imports, cross-database SQL or hidden
business decisions in SQL. S12 follows ADR-026 physically:
domain/domain-core, domain/domain-service, application, dataaccess, integration,
messaging and container (add only meaningful registered modules); container is
the only executable. Functional-core and other non-rich profiles remain
profile-native, with explicit ports and tested boundaries, not forced Maven
module clones. Gateways are not business authorities.

## Owner decisions submitted for approval

- D011-1: The eight deployables above, on the existing runtime and profiles. No
  Rust/Go/Node, graph database, GraphQL, new service-wide persistence strategy,
  premature microservice splits or alternative runtime.
- D011-2: S06/S07/S10 remain canonical owners of catalog, sporting lifecycle and
  market definitions. S11 models; S12 calculates price batches; S13 governs
  instructions, line profiles/follow/overrides and main lines; S14 owns actual
  offer and board availability; S35 owns scoped materialized views; gateways
  route/authenticate/stream only. No owner writes another service's database.
- D011-3: RB-7 is mandatory before the first real publisher or consumer. C0/C1
  inventory every affected outbox, D3 recovery semantics, identity and inbox
  invariants. Allow forward-only **nonfinancial** migrations and additive
  catalog facts/contracts needed for compliant delivery; preserve historical
  identity and payloads. No financial code or financial schema migration.
  If global RB-7 cannot be met within this authority, stop before any real
  publication/consumption and request a narrowly scoped owner decision. Do not
  hide or waive the register, silently declare partial closure, or route around
  it via a polling substitute. Independent pure/local code may be completed
  only if explicitly safe and not a workaround; report the remaining blocker.
- D011-4: Subject to C0 compatibility and source verification, use Apache Kafka
  (Kafka protocol, KRaft, one broker in the isolated sandbox) for the first
  real consumer, after RB-7. Select and record a supported concrete version,
  trusted image and digest, client compatibility, license, resource bounds,
  topology and failure/replay strategy in a scoped accepted ADR. This prompt
  authorizes this bounded choice, not other brokers, a public listener or a
  production topology. If not feasible under approved constraints, stop.
  Transactional outbox, at-least-once delivery, transactional inbox and
  deterministic event identity are non-negotiable. No exactly-once claim.
- D011-5: Canonical odds use reduced exact positive rational net return,
  exact rational/BigDecimal mathematics with explicit precision and rounding.
  No binary floating point anywhere. Versioned odds ladder, margin band,
  min/max price, move thresholds, line range/increment, coverage and freshness
  are commercial pricing controls. Apply to every strategy and validate after
  rounding. Synthetic policy values only, explicitly configured and audited.
- D011-6: Provide MODEL, REFERENCE and MANUAL strategies, actual authenticated
  trader and provider workflows and interchangeable adapter ports. Full-market
  atomic batches; one-side juice adjustment with declared counterparty policy;
  line movement targets a distinct existing canonical market identity. Never
  invent a distribution from one price or blindly copy provider odds. Calculate
  covered derivatives from the same versioned probability snapshot; refuse/
  suspend unsupported or stale coverage. Advanced calibration, hybrid models,
  correlations and universal payoff/settlement are not approved by this slice.
- D011-7: S08 accepts authenticated partner HTTP push and interchangeable
  bounded SSE-pull and WebSocket-pull adapters demonstrated with the local
  synthetic provider. Versioned normalized proposal contract, scope mapping,
  provenance, dedup, replay, sequencing, freshness and health. Provider cannot
  publish directly, bypass validation, alter sporting state or load executable
  third-party plugins. A provider can be replaced without changing the core.
- D011-8: S13 records trader (from authenticated identity), reason, input,
  previous/new price and line, calculations and policy/model/source revisions,
  decisions and outcomes. Optimistic versions, receipts, auditable refusals,
  durable instructions and clear retry/status behavior. Versioned book/profile
  follow and manual lock/override with expiry. MAIN profile is not main line;
  bounded explicit alternate profiles with no player assignment. Same-tenant
  authorized follow only, no implicit chained/cyclic follow. No override
  bypasses limits or availability; no actual risk acceptance/approval system.
- D011-9: Sporting status and commercial board state are independent. Only
  SCHEDULED + ON_BOARD appears on schedule and only IN_PROGRESS + ON_BOARD on
  live. OFF_BOARD hides from new schedule/live discovery, immediately locks
  locally on receipt for viewers already watching, and may reopen if eligible
  and fresh. Terminal sporting states cannot reopen. Sporting pause is not
  live; market-level suspension is independent of sporting suspension.
  Publication is a display/offer eligibility signal, never accepted wager.
- D011-10: Actual S35 REST read API, scoped navigation live counts distinct by
  visible event, independent of currently selected league; event filters
  across competitions and by sport/competition/season; tournament listing
  through S06 competition/season; main markets, derivatives, game props and
  player props, and immutable published price versions. Stable bounded pages,
  freshness and version fields. No scores, current clock, event observations,
  result, live data scraper, tournament bracket or outright settlement.
- D011-11: Real browser WebSocket gateway per approved gateway direction;
  independent navigation and board/detail subscriptions plus authorized staff
  odds ticker, consistent snapshot+cursor/replay, gap/duplicate handling,
  authenticated/authorized sessions, bounded queues, stale/lock semantics.
  No financial commands on sockets, no public broker or owner databases.
  WSS/secure origin in nonlocal intent; only existing controlled sandbox
  cleartext exception, not production identity/TLS approval.
- D011-12: Existing synthetic security and scoped credentials are the only
  identity basis; enforce tenant/book/profile/object scopes at every owner.
  Separate player/staff/partner audiences and role permissions, deny by default.
  Bound every new request, response, adapter message, collection, WebSocket
  frame, replay window and queue; RB-15 remains open globally. No new actual
  Google/production identity, provider credentials or external Internet exposure.
- D011-13: Extend local/image gates, architecture profiles, Docker topology,
  tests, operator runbook, nonfinancial migrations, security and observability.
  Preserve all financial gates and existing coordinated DR set; prove
  individual restored databases can accept new writes, current-boot drain,
  broker/projection recovery and no stale reopen. No downgraded gates.
- D011-14: Local autonomous implementation and local commits on
  feat/spec-011-odds-pricing-realtime only. Independent architecture,
  risk/mathematics, security/recovery and operator reviews; both gates on
  exact clean final HEAD. No push, PR, merge, release or deployment. Stop
  on material authority changes or unresolved blocking findings.

## Owner amendment of 2026-12-24 (D011-15)

The owner authorized the narrowly scoped financial RB-7 hardening and resumption at T102 from `2117b31`. This
amends D011-3, the exclusions below and PRE-02 for these items only:

- Deterministic event identity in the shared `Outbox.append`, reusing `DerivedId`.
- Forward-only uniqueness migrations in Wallet, Ledger, Transactions and Reconciliation.
- Historical event compatibility, without deleting or rewriting historical facts.
- Transactional inbox, deduplication and payload hash conflict detection.
- Automated migration, concurrency, recovery, restore and replay tests.
- Required migration manifests, architecture tests, contracts and RB-7 evidence.

It does not extend to financial business rules, balances, reservations, sagas, recovery admission, fences or
coordinated disaster recovery topology. Duplicates are not silently discarded, conflicting payloads are not ignored
and ADR-024 D3 is not weakened. After RB-7 is satisfied the remaining checkpoints through C6 continue without
further approval between them; local commits only, no push, pull request, merge or deployment.

## Exclusions

No S09 official results, actual game occurrences, match clock, observed score,
grading, S15–S23 bet products/quotes/orders/limits/exposure/promotions/settlement/
cashout or S01–S05 identity/tenancy/players/RG implementation. No max bet,
max win, max payout, stake, liability/exposure, betting acceptance, player
personalization, betslip or financial mutation. Do not touch Wallet, Ledger,
Transactions, Reconciliation, control plane, recovery epochs, financial DDL
or their approved behavior. Do not alter EBENYRA-FRONTEND, live credentials,
network/power settings, global Claude config, CI policy, production approval
or unapproved dependency versions. Do not infer house payout/settlement rules
from illustrative source material. Existing release blockers stay registered.

## Definition of done

All normative requirements and acceptance cases in spec.md and contracts pass
with real persisted service and transport evidence, approved bounded authority,
independent reviews and both local quality and image gates on final clean HEAD.
A manual and provider change visibly update an already-connected authorized
client without page refresh; off-board locks/removal and re-onboard are proved.
No partial implementation, mere contract, mock transport, or skipped gate is
reported as complete. The owner retains publication and merge approval.

## Owner decision 2026-12-26: temporary development and publication workflow

Applies only to `feat/spec-011-odds-pricing-realtime`, and expires at final delivery of Spec 011. It supersedes, for
this branch, the earlier "local commits only, no push" and the rule that the full local gate runs before every commit
and push.

- Each slice still runs its unit, integration, architecture, formatting and static analysis checks, its regression
  tests and its independent reviews.
- Intermediate commits may use `git commit --no-verify` once those checks pass.
- Checkpoint pushes to this branch may use `git push --no-verify origin HEAD:refs/heads/feat/spec-011-odds-pricing-realtime`,
  after a clean working tree and a secret scan of the tree and of the unpublished history. The repository is public:
  no credential, private key, environment file or sensitive artifact is published.
- The image gate runs at integration checkpoints, before the sandbox broker is enabled, and at final delivery.
- Hooks are not changed or disabled, no test is weakened, no finding is suppressed and no evidence is made up.
  Deferred full validations are recorded in [evidence/deferred-validation.md](evidence/deferred-validation.md).
- Final delivery uses `scripts/push-checked.sh`: both complete gates pass on the exact final HEAD, including the
  financial tests, disaster recovery, Kafka recovery, database restores, image scan and SBOMs.
- No force push, push to main, pull request, merge, tag or deployment.

## Owner decision 2026-12-27: sandbox gateway sessions and token forwarding

Approved for the development sandbox only, on these conditions.

1. The temporary realtime session store in S35 is not an identity provider or an authorization authority. Sessions are
   scoped, expiring, revocable and replaceable by the future Identity service.
2. The API gateway may forward the caller's token only to explicitly authorized internal services for which that token
   is valid. Downstream services enforce authorization and scope independently. No privileged fallback credential, no
   spoofable identity header, no token logging.
3. WebSocket subscriptions, replay and reconnect enforce the same tenant, book, profile and authorization boundaries
   as HTTP requests.
4. The sandbox-only limitations stay explicit. No production-readiness claim, and no expansion into the future Identity
   specification.
5. The 60-second expiry of a manual price is recorded for the final functional review (below).

## For final functional review: expiry of a manual price (owner, 2026-12-27)

A price expires 60 seconds after it was made, also when a trader set it by hand. The review must decide who keeps an
unchanged price on offer, keeping three things apart:

- **Price validity**: how long one calculated price may be offered.
- **Provider freshness**: how old the source observation behind it is. Stale provider data is never renewed silently.
- **Event authority**: whether the sporting and board state still permit any offer.

Nothing is changed until then: expiry stays fail closed.

## Owner decision 2026-12-27: feed following and manual locks

Approved on these conditions.

1. S13 may poll S08's existing authenticated read API: bounded, configurable, version-aware, idempotent. ADR-028 is not
   amended and no Kafka publisher is added.
2. A follow rule names its controlled markets, profile and source. Publication generations stay coherent; no market is
   mixed in or withdrawn silently.
3. A manual lock takes precedence over automatic provider and book-follow updates. Actor, reason, scope, revision and
   expiry are persisted.
4. Unlocking requires fresh authoritative data and pricing validation. A lock never bypasses safety invalidations,
   sporting cancellations or pricing limits.
5. Providers need not supply every derivative where a compatible model calculates the supported derivative family.
   Unsupported probabilities are never invented.
6. Stale, duplicated and out-of-order provider updates do not overwrite newer instructions or manual locks.
7. Book-follow rules have no circular dependencies and enforce tenant and book scope.

Also: intermediate commit and push workflow unchanged; both complete gates on the exact final HEAD; remaining gaps
reported; no merge and no Kafka enablement without approval.

## Owner clarification 2026-12-27: derivatives (required for Spec 011)

Alternate spread and total lines are owned and calculated exclusively by EBENYRA. Providers and traders supply the main
line, main-line odds and independently defined markets (game props, player props), not alternate lines or their odds.
S13 orchestrates generation from a versioned configuration: number of lines including the main line, point increment,
distribution above and below, applicable sport, market type and profile, and commercial pricing constraints. A change
of main points or odds makes S12 recalculate points and odds of the family with a compatible model. Canonical S10
identities, no duplicates, immutable price history, one coherent generation published by S14. No distribution is
fabricated from a single quote; an unsupported derivative is refused or suspended explicitly. This is a functional
acceptance requirement (DF-01 to DF-04, A16 to A19 in spec.md), not a later option.

### Further clarification, 2026-12-27 (DF-05 to DF-08, A20 to A22)

- Providers and traders supply main points and odds, independently defined markets and props; never derivative points or
  odds line by line.
- Trader configuration per event, market family and profile: enabled, lines above, lines below, increment, policy and
  limits. Asymmetry allowed. Versioned, persisted, audited, authenticated API.
- Recalculate on a change of main points, main odds, configuration, model or policy.
- Exact mathematics; documented and validated calibration by which main odds move derived prices; a more favorable
  handicap never pays more under equal policy; unsupported derivatives are refused or suspended explicitly.
- S13 owns configuration, follow rules, locks and orchestration; S12 calculates points and odds and validates limits;
  S10 owns identities (reused, never duplicated); S14 publishes coherently and withdraws uncovered lines; S35 exposes
  family members; the realtime gateway propagates changes.
- Not introduced: betslip Buy Points, wager acceptance, settlement, scores, real money, production approval.

Implementation reading, to be confirmed by the owner: the required calibration is a one-parameter adjustment of the
approved model distribution so that its fair probability at the main line equals that of the main odds without margin,
refused beyond a configured bound.

## Owner approval 2026-12-27: calibration, recalculation, limits and two requirements

The owner confirms, for the development sandbox and subject to the conditions of the independent mathematical review,
the bounded one-parameter calibration above. This settles the implementation reading.

- Derivative families are recalculated automatically when an applicable model or pricing policy is activated or
  changed. Draft versions trigger nothing.
- A versioned applicable pricing policy with narrower family-specific limits is enough for Spec 011. There are no
  per-family margin overrides.
- Provider follow rules must follow a main line whose points change, without every candidate line being mapped
  beforehand (DF-09, A23).
- A change from scheduled to live must support fresh, valid pricing and derivative generation, without bypassing the
  validation of event revision or model coverage. Unsupported or stale models fail closed (DF-10, A24).
- All mathematical, concurrency, audit, publication and realtime acceptance tests remain.
