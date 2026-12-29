# Spec 011 — Functional specification

Normative with scope.md and contracts/. Existing accepted ADRs and constitution
govern implementation; resolve conflicts explicitly in C0 instead of overriding
them. IDs below map to tasks.md and evidence. All examples are synthetic;
all API contracts proposed for this slice, not previously deployed APIs.

## User journeys

1. Trader finds an event and its main lines, sees latest price versions,
   calculates an odds change, records a reason, commits with expected versions.
   The entire coherent market changes, affected covered derivatives reprice,
   and an authorized connected user receives actual price deltas. Audit records
   who, why, when, old/new, calculated results, strategy and inputs.
2. Authorized partner pushes a normalized quote via API or interchangeable
   local SSE/WS feed adapter. S08 validates/map/dedups; S13's follow/lock policy
   admits or rejects it; S12 recalculates, S14 publishes only a current coherent
   snapshot; S35 and WebSocket update. A trader may override/lock; replay cannot
   undo a newer instruction.
3. A planned Argentina vs Germany fixture is on the schedule board. The player
   selects another league. When S07 switches the fixture to IN_PROGRESS,
   independently subscribed sports navigation indicates soccer live (count
   distinct events; live sports ahead of regular). LIVE all or filtered by
   league returns only visible live fixtures. No score/clock is supplied.
4. Trader takes the event OFF_BOARD during a price update. Existing watchers
   see locked/unavailable selections; new lists omit it, nav count decreases.
   Eligible re-onboard requires fresh prices and permissions. A terminal
   cancellation/end never reopens. No actual wager can be submitted in 011.

## Functional requirements

| ID | Requirement |
| --- | --- |
| PRE-01 | Verify merged Spec 010 tree, epoch-binding evidence, existing profile registry and all relevant ADRs; do not reopen completed work. |
| PRE-02 | Prove RB-7 global prerequisite before any actual publisher/consumer; no financial edits. Broker decision and identity/inbox migrations reviewed first. |
| MOD-01 | Persist immutable model definitions, explicit synthetic scenarios, parameter/artifact versions, coverage and validation/approval history in S11. |
| MOD-02 | Exact probability mass, non-negative finite weights, normalized sum, bounded scenario space, explicit supported period/statistic/participant semantics. Fail closed on incomplete coverage, wrong pinned revision or retired model. |
| MOD-03 | Model output provides immutable probability snapshot, source/assumptions and reproducible evaluator version; no commercial margin in S11. Manual/reference path works without claiming model support. |
| PX-01 | Convert canonical American/decimal/rational odds without binary floats; preserve exact factor, display format and deterministic ladder rounding policy. |
| PX-02 | Versioned mathematical and commercial pricing policies; validate min/max price, move thresholds, margin, increments, range, coverage and expiry after rounding. |
| PX-03 | MODEL computes coherent selection batch from approved distribution; REFERENCE normalizes complete compatible reference odds, removes vig under declared policy then re-applies own margin; MANUAL validates explicit batch or recalculates counter-side(s) according to policy. |
| PX-04 | Push/half-win/half-loss aware pure pricing evaluator; two-way, 1X2, total/spread and alternative lines, bounded supported derivatives, game/player props with explicit coverage or manual quote. Reject unknown rule semantics. |
| PX-05 | Immutable pricing history; atomically persist full selection sets and calculation explanation; no partial write or historical repricing; optimistic version, idempotency and transactional fact. |
| TD-01 | S13 trader workflows for full prices, one-side juice change, main-line move, suspend/resume, follow rule and manual override/lock with expiry, explicit reason and scoped authorization. |
| TD-02 | Durable instruction history, receipt and final state; actor derived from auth, old/new versions, inputs, source/policy/model, affected market/derivative versions and refusal reasons. Correlatable to publication. |
| TD-03 | Profile MAIN distinct from main line; alternate scoped profiles without player assignment; deterministic precedence; no cyclic/chained or unauthorized book/provider follow. |
| TD-04 | Whole-family update is either coherent publication or unavailable; ambiguous remote result queried/retried with stable key. A delayed feed or old workflow cannot overwrite a newer version or OFF_BOARD. |
| DF-01 | Alternate spread and total lines are owned and calculated by EBENYRA only. Providers and traders supply the main line, its odds and independently defined markets (game and player props), never alternate lines or their odds. |
| DF-02 | S13 generates the family from versioned configuration: number of lines including the main one, point increment, distribution above and below the main line, sport, market type and profile, and commercial pricing constraints. |
| DF-03 | A change of the main points or odds makes S12 recalculate points and odds of the affected family with a compatible probability model. No distribution is fabricated from one main-line quote; an unsupported derivative is refused or suspended explicitly. |
| DF-04 | Family markets have canonical S10 identities without duplicates, price history stays immutable and S14 publishes the family with its main line as one coherent generation. |
| DF-05 | A trader configures, per event, market family and pricing profile: derivatives enabled or disabled, number of lines above and below the main line (not necessarily equal), point increment (for example 0.25, 0.50, 1.00), pricing policy and commercial limits. Total lines = main + above + below. The configuration is versioned, persisted, audited and managed through an authenticated API; stale versions are refused. |
| DF-06 | A change of main points, main odds, derivative configuration, or applicable model or pricing policy recalculates the affected family automatically when the new version is activated or changed. A draft version triggers nothing. Family limits narrow those of the applicable pricing policy; there is no per-family margin. |
| DF-07 | S12 prices every selection of every line from compatible distributions, the main-line inputs, market and payout semantics (push, half win, half loss), margin, versioned ladder, limits and rounding, in exact arithmetic. Main odds reach derived prices through a documented, validated calibration. No copied odds, fixed price steps or probabilities invented from one quote. Under the same commercial policy a more favorable handicap never pays more. |
| DF-08 | S14 publishes a family as one generation and explicitly withdraws lines no longer configured; disabling withdraws the alternates and deletes no history. Locks, follow precedence, invalidation and safety restrictions apply unchanged. S35 exposes main line and derivatives as distinguishable members of one family and the realtime gateway propagates their changes. |
| DF-09 | A provider follow rule follows a main line whose points change: the new line is resolved to its canonical S10 identity and its family generated, without candidate lines being mapped beforehand. |
| DF-10 | After a change from scheduled to live, prices and families are generated anew from inputs valid for the current event revision and covered by a model for it. No revision or coverage check is bypassed; an unsupported or stale model fails closed. |
| FEED-01 | S08 provider registration/credential binding, explicit external-event/market/selection mapping to pinned IDs; validate completeness, exact formats, source, timestamps and sequence. |
| FEED-02 | Versioned authenticated REST push, local synthetic SSE pull and WS pull adapters demonstrably use same normalized acceptance path, reconnect/resume and dedup. No plugin executes third-party code in domain. |
| FEED-03 | Durable cursor, receipt, dedup, bounded quarantine/dead letter, health/freshness and recovery; incomplete, unauthorized, stale, out-of-order, malformed or unmapped input fails closed. |
| BOARD-01 | S14 stores event board intent per tenant/book, effective availability and reasons; individual market states independent, latest validated price versions and dependency freshness. |
| BOARD-02 | Schedule/live/off-board/pause/terminal semantics from scope; off-board locks immediately on subscribed update, re-onboard explicit and valid. Stale dependencies fail closed without implicit reopening. |
| BOARD-03 | Atomic publication snapshot with version, pinned event/catalog/price/policy versions and effective state. Owner revalidates before publish; no assumption of cross-DB atomicity. |
| READ-01 | S35 actual stored CQRS projections, scoped navigation and distinct live counts, all/league/sport/season/tournament queries, event list/detail with stable bounded query pagination. |
| READ-02 | Main markets, alternate derivatives, game props and player props; groups based on explicit typed configuration and pinned catalog, not name/regex heuristics. Expose prices, selection identities, format, offered state, version, asOf/freshness. |
| READ-03 | Read API separates player/staff/partner; no private model inputs, credentials, trader audit or cross-scope leaks to player. Off-board omitted from discovery; explicit authorized watch can see only appropriate invalidation. |
| RT-01 | Real message relay and transactional inbox after PRE-02. S35 materializes committed changes; versioned scoped cursor and replay records. Gaps/reordered/duplicated/stale producer facts cannot silently corrupt views. |
| RT-02 | API gateway routes only explicit namespace and methods, enforces auth/scope/limits/deadlines; owners reauthorize. WS authenticated handshake, allowed origin, separate scopes, resource bounds and heartbeat. |
| RT-03 | Real WebSocket navigation, board, detail and staff ticker subscriptions; independent filter scopes, durable snapshot/cursor replay with no gap, duplicate detection/reconnect/resnapshot and stale/lock state. |
| RT-04 | Auth expiry/revocation and scope change close or reauthorize connections, reject arbitrary topics, slow consumer bounded/disconnect, safe logging and backpressure. |
| OPS-01 | Every service registered, private DB and migration, Docker image, isolation, health, bounded resources, Grafana metrics/runs, contract docs and operator runbook. |
| OPS-02 | Broker restart, duplicate delivery, consumer restart, rebuild and restore of new DBs with new write proof, real current-boot SIGTERM; preserve full financial DR and all existing tests/gates. |
| OPS-03 | Independent four-domain reviews, all blocking issues resolved and re-reviewed, exact-head Local Quality and Image gates; honest evidence and no publication. |

## Owner decisions of 2026-12-28

### Staff odds ticker

A live staff ticker is delivered over the authenticated WebSocket from bounded, authenticated polling of the owners.
It enforces staff-only permissions, tenant and book scope, session revocation and bounded replay. S13 does not become a
Kafka publisher. Upstream polling is shared: it does not grow with the number of connected clients. The ticker tells
instructions apart from calculated and published price changes and shows old and new points and odds, profile, source,
actor, reason and time.

### Line profiles (T304)

A pricing profile is not a main line and a derivative family is not a pricing profile. Derivative families do not
replace or complete the profile registry. S13 keeps a minimal, scoped, versioned registry of MAIN and alternate pricing
profiles; each profile has its own main-line pointer, derivative configuration, pricing policy and follow rules. Player
assignment of profiles and permanent identity integration are outside Spec 011.

### Market classification and pending facts

Markets are classified by configuration keyed by sport and market template as `MAIN`, `GAME_PROPS`, `PLAYER_PROPS` or
`OTHER`, never by a global rule. The role of a line (`PRIMARY`, `DERIVED`, `NOT_APPLICABLE`) is a separate dimension
(owner instruction of 2026-12-28; it replaces the earlier `DERIVATIVES` classification). The
four authorized fact publishers may mark what is still to be sent in a table of their own, keeping the immutable outbox
history, atomicity, stable identity, payload hashes, ordering, idempotency and recovery. The publisher scope does not
grow.

## Acceptance matrix (actual executable evidence required)

| Case | Proof |
| --- | --- |
| A01 | Exact conversions, +100/-100 canonical equivalence, decimal roundtrip, invalid inputs, deterministic tie/ladder, extreme bounds, no float/double. Golden examples and seeded property tests. |
| A02 | No-push 2-way and 3-way normalized margin; integer-line push, quarter split, effective implied vs unconditional; post-round margin boundaries. Independent mathematical reviewer checks equations and golden values. |
| A03 | Same approved synthetic distribution drives opposite spreads, alternate totals/spreads and 1X2/DNB/double chance where defined; monotone fair probabilities, clear unsupported coverage; no fake independence for props. |
| A04 | Manual complete batch and one-side recalculation (2-way), whole market rejection when stale/over limit; full or explicitly approved counterpart allocation for 3-way. Idempotent retry, conflicting key and concurrent version race. |
| A05 | Move main line to another defined market (2.50 vs 2.5 same canonical identity, 3.5 distinct); profile differences and old price history unchanged. |
| A06 | Authenticated synthetic partner push plus SSE/WS adapter reconnect/duplicate/gap; mapped valid feed causes calculated/published update and full audit; stale/malformed/cross-book refused; lock/expiry and source change. |
| A07 | Game prop e.g. next synthetic condition first scoring side in interval, HOME/AWAY/NONE; player prop with pinned eligible roster. Price via explicit manual full batch and model only with covered semantics, no observed score/result. |
| A08 | Scheduled ON_BOARD, moves to LIVE while navigation subscribed to a different league; global and filtered lists/counts correct; tournaments via competitions/seasons. Another sport fixture ensures not football hardcoded. |
| A09 | OFF_BOARD races with newer price, removes event from discovery and emits lock invalidation; stale price/restore cannot reopen; re-onboard explicit. SUSPENDED/POSTPONED/CANCELLED/ABANDONED/ENDED safeguards and individually locked markets. |
| A10 | Snapshot concurrent with update, subscribe after snapshot, duplicate/out-of-order/gap, replay within bound, cursor too old/resnapshot, reconnect/restart. Real WS frames across process boundaries; no refresh or mocked final transport. |
| A11 | Separate tenant/book/profile sessions, spoofed headers, forged/expired/unauthorized provider and player-to-trader calls, origin/handshake checks, scoped ticker, logout/revoke, unauthorized detail and replay refusal. |
| A12 | Fault between aggregate and outbox write rolls back; crash after send before relay mark; inbox atomic rollback and retry, conflicting deterministic ID payload refusal, old producer version, poisoned dependency fail closed. |
| A13 | Projection/offer recovery after independent DB restore or broker replay; rebuild from owner snapshot + watermarks with no gaps; restore verifies data and subsequent valid write/consume, no stale reopen. |
| A14 | All new endpoints and frames have tested input/output caps; oversized/replay flood, slow consumer, bad mapping/fan-out and bounded retries. Metrics and operator remediation with no secrets. |
| A15 | New services and gateway images build, isolated DB access negative tests, SIGTERM from current boot, previous coordinated financial DR and tests unchanged; image vulnerability scan and SBOMs; actual results on exact HEAD. |
| A16 | A configured total and spread family is generated around the main line: the configured count, increment and above/below distribution; canonical identities (2.50 = 2.5), repeated generation creates no duplicate market; profiles and market types keep separate configurations. |
| A17 | A change of main points, and a change of main odds only, each recalculates points and odds of the family in one generation; earlier price versions are unchanged; no provider or trader input carries an alternate line or its odds. |
| A18 | Without a compatible approved model, with a line outside coverage, a violated commercial constraint or a partial failure, the derivative is refused or suspended with a recorded reason; no price is invented, and a family is never published partly stale. |
| A19 | A lock, trader instruction, stale or duplicated provider update and sporting cancellation behave for a generated family as for its main line. |
| A20 | Derivatives enabled and disabled; symmetric and asymmetric counts; quarter and half increments; changed counts and increment; disabling withdraws alternates and keeps history. Example: main -0.50, 3 above, 3 below, step 0.25 gives +0.25, PK, -0.25, -0.50, -0.75, -1.00, -1.25. |
| A21 | Exact golden values; opposite spread signs; Asian Handicap push and split settlement shares; directional price consistency; a main-odds-only change moves derived odds; commercial limits and invalid input refused. Independent mathematical review. |
| A22 | Generated families under manual locks and provider updates; duplicate prevention and idempotent repetition; one coherent publication with no mixed or partial state visible; view and realtime updates show family membership. |
| A23 | A provider moves the main points to a line that was never mapped: the canonical market is resolved once, the family moves with it, the lines no longer covered are withdrawn, duplicates and out-of-order updates change nothing. |
| A24 | Scheduled to live: old prices and families cannot be offered or carried; with a model covering the live revision the family is generated anew, without one it is refused or suspended and stays so. |

## Nonfunctional boundaries

Use explicit decimal/rational scales, version/size limits and deadlines; each
synthetic limit has configuration, default, units, hard maximum and rejection
test. No invented capacity target, profit promise, betting eligibility or
real-money readiness. Projection latency may be measured only as actual
sandbox observation; no production SLO claim. Document all residual blockers.
