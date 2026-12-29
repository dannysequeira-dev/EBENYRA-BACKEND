# S11 / S12 — probability and pricing contract

Status: normative proposed v1. Scope and spec.md set the authority. Decimal
values on JSON are canonical strings; UUIDs/revisions reference actual owners.
No wagering or official result calculation.

## Exact mathematics

Use a reduced rational net return r = numerator/denominator, both positive,
and total decimal factor d = 1 + r. American +A (A >= 100) gives r=A/100;
-A gives r=100/A. +/-100 are one canonical value and display +100 unless
explicit formatting differs. Decimal d > 1 yields r=d-1. Refuse missing,
nonfinite, invalid scale, exponent abuse, zero, overflow/oversize and impossible
price. Exact rationals via bounded BigInteger; BigDecimal with a documented
precision/scale and explicit rounding when needed (not an approximation
silently promoted into a new exact source). No float/double or double-based
math functions. Display conversions never mutate canonical price.

For a covered synthetic selection, a = P(full win) + P(half win)/2 and
b = P(full loss) + P(half loss)/2. Push/void contributes neither. Fair net
return r=b/a, since a*r-b=0; fair total d=1+b/a. Refuse degenerate a or b
zero rather than create infinite/zero-net quotes. Effective implied q=1/d =
a/(a+b), not necessarily unconditional win probability. For opposing
complementary selections with the same push/split semantics, the fair
effective q values sum to one. For an exhaustive mutually exclusive no-push
market the fair q equals its event probabilities. Never apply that summation
to overlapping outcomes (e.g. three double-chance selections as a partition).

For eligible complete normalized market families, proportional overround method:
target T=1+m, adjusted q_i=T*p_i (p_i are fair effective shares, sum 1);
require each q_i strictly between 0 and 1. Offered factor = 1/q_i before
rounding. For a complete reference batch with compatible payoff semantics,
derive implied shares 1/d_ref, divide by their sum, validate source overround
and eligibility, then apply the local T and ladder. Reference de-vig is a
declared approximation, not proof of true probability or distribution.
Reference-only price cannot generate alternative spread/total lines, props
or correlations without an independently compatible model or complete
explicitly mapped derivative reference batch. Manual full batch does not
claim fair probabilities; prove post-round validity.

Ladder is a versioned ordered list of allowed canonical factors (may use
versioned American tick table); convert exactly, deterministic tie policy.
Default synthetic policy: nearest allowed factor no later than the requested
factor (floor in decimal total factor = never improve requested payout),
or explicit nearest rule with ties toward lower factor. Refuse outside ladder,
not clamp into acceptable range. Compute implied shares and overround from
**actual rounded factors**. Verify allowed price/line and margin band; refuse
the batch if rounding cannot meet band and other constraints. For mutually
exclusive exhaustive complement markets, sum implied q >= 1 and policy band
must hold. Do not advertise this as sufficient for all cross-market arbitrage
or expected profit. For push/split complements validate shared payout
semantics and effective q, not a fake unconditional partition. For nonpartition
props use only explicitly supported evaluation/pricing policy; reject if no
validated method. No general solver or cross-market arbitrage certification.

One-side MANUAL change: accept exact requested allowed ladder point, freeze
target T from current versioned policy, q_counter=T-q_requested for two-way
partition. Recompute counter price, round and revalidate full batch. For
3+ outcomes default require full batch; optional explicitly configured
proportional redistribution of residual T-q_requested across *prior effective
implied shares* of other sides (ratios normalized), never assume equal
distribution. Reject if unsupported, residual invalid or stale. Example
synthetic golden inputs no fees: fair .5/.5, target m=.05 yields d=40/21
before rounding; offered -110/-110 gives d=21/11 and overround 1/21.
At a 20% push, 40% full win and 40% full loss, fair factor 2 even though
unconditional P(win)=.4. Quarter split example: half win probability .2,
full win .3, full loss .4, push .1 -> a=.4,b=.4,d=2.
Golden values and property tests must independently reproduce these.

## Model/evaluator and derivatives

S11 stores definition, parameter set, approved immutable model version,
validation report, artifact hash, provenance, pinned sport/fixture/period/
statistic/participant references, effective coverage, expiry and retirement.
Implement a bounded exact discrete synthetic joint distribution over paired
non-negative side counts for supported test sports/periods. Weight strings or
integer ratios sum exactly 1; bounded sizes, no negative mass, residual explicitly
zero for finite fixture. Support validation/approval and deterministic replay
of version; do not fake calibration/backtest evidence. Additional synthetic
condition/participant scenarios only with explicit coverage and exact evaluator,
not inference from counts. No likelihood/Poisson/trained model requirement,
production predictive claim or live observation feed. In-progress can use
current synthetic approved distribution or manual/reference; stale fails closed.

Pricing evaluator (pure, versioned, no network/persistence) uses a registered
pricing-rule ID/version plus exact pinned S10 semantics/line/period/sides to
compute payout *weights* for hypothetical scenarios only. S10's symbolic
ruleContractId/version remains unresolved for actual settlement; pricing
does not flip ruleResolvable, invent house rules or authorize settlement.
Support 1X2 (including draw), two-way non-draw partition when actually
exhaustive, totals OVER/UNDER with push at equality, oppositely signed
side handicaps with push at equality, supported Asian quarter line split
into adjacent half-step lines with equal halves, DNB and double-chance
as separately valid defined markets. DNB conditions draws as push;
do not treat overlapping double-chance alternatives as one exhaustive
partition. Require explicit side orientation, measure, and line increments.
Quarter outcomes aggregate half win/loss/push; reject semantics that cannot
be interpreted by the registered evaluator. Evaluate alt totals and spreads
against *same* model version; fair probability monotonicity and opposite-line
symmetry checked before commercial margin. Never infer a curve from a single
main line or create duplicate S10 identities.

Game/player props: explicit typed S10 template, event/statistic/window and
eligible pinned roster. Manual complete partition accepted only with structural
and mathematical/commercial validation, clear MANUAL provenance and no invented
unconditional probabilities. Model if dedicated covered synthetic scenarios
exist; uncovered dependents are refused/suspended, not extrapolated. Include
HOME/AWAY/NONE first-scoring condition example and a synthetic player over/
under without any actual goals, results or current time/score. No SGP,
correlation price, buy points wager or universal derivative system.

## Versioned policy and service API

S12 owns scoped immutable policy snapshots under authorized trader/admin
commands including odds format/ladder version, target and min/max overround,
min/max canonical factor, max absolute implied-share move per selection,
line range/increment, allowed market/evaluator/strategy, model/feed max age,
max batch/affected-family size and rounding method. Make boundaries explicit,
inclusive/exclusive, bounded, effective dates, reason, actor and optimistic
revision. A change does not auto-authorize currently stale prices. Sandbox
defaults seeded and named synthetic; no stake, payout or exposure controls.
Use versioned commands/receipts and read APIs; exact API contract published
versioned as part of implementation, compatible common platform errors.

| Owner | Operation |
| --- | --- |
| S11 | POST /internal/v1/models; POST /internal/v1/models/{id}/versions; validate/approve/retire version with expected revision; GET immutable version/snapshot and paginated history. |
| S12 | POST /internal/v1/pricing-policies; revise/activate with expected version; GET scoped/versioned policy. |
| S12 | POST /internal/v1/price-calculations; full selection set and strategy input, pinned catalog/model/policy/source, expected current price version, instruction ID, reason/idempotency. |
| S12 | GET /internal/v1/prices/{marketId}?profileId=...; GET version/history/calculation receipt, bounded and scoped. |

All calls include explicit tenant/book, auth identity and scope (profile where
applicable); contract uses existing idempotency receipts and status error shape.
Price batch identity = (tenant, book, profile, event, market). Batch contains
complete no-duplicate selections from pinned defined market revision, exact
odds, fair/effective shares where known, method, pre/post margin, ladder and
rounding evidence, dependency/model/policy/source revisions, validUntil,
instruction/correlation, actor/reason and monotonic batch version. Write batch,
pointer and durable fact in one local transaction. Immutable history and
conflict on same idempotency key/different normalized request. Every rejected
calculation has bounded audit/refusal record distinguishable from price
version, without leaking other scope. An affected family has generation ID,
expected member set and versions; S14 never mixes incomplete new generation.
Calculation is not publication. Pricing and publication have separate versions.
