# Derivative families (DF-01 to DF-08)

Status: the calibration (slice 1) is implemented, its golden values are executed tests and an independent review found
it sound for building on; everything else here is design. Conditions for the service slice: a versioned policy bound
`maxCalibrationShift` well below 1, one calibration per family outside the database transaction, replay data kept with
each derived price (`n`, `q(1)`, `q*`, overround, main line and version, model version and hash) and marked as rounded
where it is, and no older derivative kept beside a new main line. The owner confirmed the calibration method for the development sandbox on 2026-12-27, subject to those conditions.

## Calibration

- Statistic: totals `T = home + away`; spreads `T = home - away` in home orientation. The S11 distribution is collapsed
  to integer weights `c_t`.
- One-parameter tilt `w_t(x) = c_t * x^t`, `x > 0`. At the main line solve `W(x) / (W(x) + L(x)) = q*`, the effective
  share of `Evaluator.share` (push counts to neither side; quarter lines split over two half-step lines). `W/L` rises
  strictly with `x`, so the root is unique. An empty side is refused.
- Target `q*` and family overround: a main price with a fair share (REFERENCE, MODEL) uses it and `1 + margin`; a
  stated price (MANUAL, one side) uses `i1 / (i1 + i2)` and `i1 + i2`, with `i = 1 / decimal factor`. A manual main is
  therefore published as stated; a provider main loses the provider's margin and gets ours.
- Exact scheme: `x = n / 2^32`, `n` in `[2^30, 2^34]`; integer weights; bisection for the largest `n` with
  `q(x) <= q*` (at most 34 steps, no tolerance). Refused when the root is outside the bracket or when
  `|q(1) - q*|` exceeds the policy's `maxCalibrationShift`. Store `n`, `q(1)` and `q*` for replay. Numbers reach about
  13,700 bits.
- Derived price: `snap(q_L * overround)` on the policy ladder, then price range, margin band, line and move limits. A
  line more favorable to home than the main uses `max(q_L, q*)`, a less favorable one `min(q_L, q*)`, and the rounded
  family is checked, so a better handicap never pays more. A derivative is valid no longer than its main.
- A derived price is carried only with its main line, carried at the version that shaped it, under the same policy and
  with no line priced anew beside it; it is never a main line itself. A line whose price lapsed is derived again without
  a move limit, since it has no live price to move from.
- Limit: each family has its own tilt; prices are not certified against arbitrage across families.

Golden example: home margin -1, 0, 1, 2 with equal weights, main -0.50, three lines each side, step 0.25, rounding
DOWN.

| Home line | main -110/-110 | main -300/+200 |
|---|---|---|
| +0.25 | -300 / +230 | -1475 / +580 |
| PK | -235 / +186 | -1150 / +510 |
| -0.25 | -150 / +122 | -480 / +285 |
| -0.50 | -110 / -110 | -300 / +200 |
| -0.75 | +122 / -150 | -230 / +158 |
| -1.00 | +186 / -235 | -165 / +116 |
| -1.25 | +230 / -300 | -110 / -128 |

The second column has `q* = 9/13`, overround `13/12`, `x = 3/2` and a shift of `5/26`.

## Ownership

- S12: new strategies `DERIVED` (no odds; names model version and main) and `CARRIED` (re-issues a current price with
  its own expiry, never renewing it). A refused derivative is excluded and recorded; the main still prices.
- S13: versioned `trading_family_config` (profile, event, family: anchor, enabled, above, below, increment, model,
  policy version, limits), API `/internal/v1/trading/derivative-families`, expansion of each stated main line into the
  family before the instruction is recorded, at most one stated line per family, 50 markets per instruction.
- S10: S13 lists the event's markets, creates missing lines through the existing create endpoint under a new
  `markets:create` permission, and copies the main's selections.
- S14: carries line and main market, withdraws omitted members, suspends derivatives with their main.
- S35: exposes line, family role and main market; shows a profile open only when all members of a generation arrived.
- Realtime: unchanged; a market change already produces an event change.

## Known constraints

- Every fixture status change raises the event revision, which market and model pin: a line first created after such a
  change cannot use the main line's model version.
- DF-10 gap, found by reading the code and not yet reproduced: S12 compares a model with the revision the market
  pinned when it was made, and neither S12 nor S14 compares a price with the current fixture revision. A market's
  pinned revision and identity are immutable. The DF-10 slice must require model and price to cover the current fixture
  revision, and take down offers priced for an earlier one.
- Pricing policy is per tenant and book; a family can pin a version and narrow limits, not set its own margin.

## Slices

1. S12 math and method record, then independent mathematical review.
2. S12 `DERIVED`, `CARRIED`, limits, refused lines.
3. `markets:create`, S13 configuration, line planner, market resolution.
4. Expansion, main-line pointer, withdrawal, recalculation worker.
5. Following and locks with families; book following of carried and derived prices.
6. S14 and S35 family fields.
7. End to end, runbook, metrics.

## Family configuration (implemented)

`GET` and `POST /internal/v1/trading/derivative-families` (gateway `/staff/v1/trading/derivative-families`). A family is
one profile, event, template, period and set of conditions other than the line; any market of it names it. A version
states enabled, lines above and below (at most 49 together), increment (a multiple of 0.25), optional lowest and highest
line, and the model. Versions are appended, the expected version is required. Limits of the family's own cover the line
bounds only; price and margin limits are those of the applicable pricing policy. Nothing generates lines from it yet.

## Conditions carried forward from review

- S13 refuses stated odds on a family's alternate lines (DF-01): S12 cannot tell that a market is one, and a stated price
  on it leaves the family.
- A one-side change of a derived line keeps no calibration, and `MIXED_MODELS` looks only at a carried main. S14 must
  suspend derivatives with their main (slice 6).
- Tests still missing: the family order check failing on each side; the main moving concurrently with a carry; reading a
  generation with refused lines.

## Design of DF-10 (scheduled to live)

Markets and prices keep the revision they were created at as provenance. A price also states `pricedEventRevision`, the
fixture revision it was made for.

- S12: it reads the current fixture revision from the event owner itself (the caller states none); the model must cover
  that revision, not the market's pin. A reference quoted before the last status change is refused. CARRIED
  and one-side changes are refused when the current price was made for another revision or states none. A derived line
  made for an earlier revision has no move limit; a main line keeps it.
- S14: refuses a whole generation when any price states no revision or another one than the fixture's current revision.
  The quote-age check is S12's alone; S13 states the instruction's time for a manual price so that a late retry cannot
  pass it off as new. Offers already open stop counting through the board revision, within
  the time S14 takes to learn of the change (at most its authority age).
- S11 gains a read of the approved model version that covers a given event revision, for automatic recalculation.
- Every fixture revision, not only going live, therefore needs its own model version; without one the lines are refused.
  A manual pre-match price is not reused; a trader states it again.

## DF-09 (a main line that moves, implemented)

- S08 proposal schema version 2 adds `mainLine`; version 1 and its hash are unchanged. A mapping that follows the line
  names an anchor market, which supplies everything but the line. Readers of the anchor's own line never receive these
  receipts; a separate read serves them. S08 creates no market.
- S13 resolves the canonical S10 market (list, else create), expands the family and records one instruction with the
  new main, its lines and the withdrawn ones. Ordering is keyed by the anchor. Locks are judged over old and new members.
- A rule marks the anchor with `followsLine` (provider sources, no model). `GET
  /internal/v1/feed/markets/{id}/line-proposals` serves what moves the line. Without a configured family, the line that
  was left is withdrawn. A line that cannot be calculated from the new main line is left out, and S14 suspends its
  earlier offer (`SUPERSEDED_GENERATION`).
- The rule states the lowest line, the highest line and the largest step of each anchor; there is no default. A line
  outside them, or no quarter line, is skipped (`LINE_OUT_OF_BOUNDS`) before any market is found or made. The first
  step is measured from the anchor's own line, later ones from the current main line. A lock on the anchor or on the
  current main line stops following. A family whose line is followed is named once in a rule.
- Known limits: the line's sign follows the anchor market's convention, which the provider must be told; a line that
  returns while it still has an earlier price is held to the move limit of that price, also when that price has lapsed.
  After a skipped line the old main line stays on offer until it expires, so `LINE_OUT_OF_BOUNDS` should alert.
  The step is per message, so lowest and highest are the real limit.

## Order of work

DF-10 pricing and publication checks, then family expansion (slice 4), then DF-09.

## Owner decisions of 2026-12-27

- Activation or change of an applicable model or pricing policy recalculates families automatically; drafts do not.
- A versioned applicable policy with narrower family limits is enough; no per-family margin overrides.
- Dynamic main-line following (DF-09) and scheduled-to-live generation (DF-10) are required.

## Expansion (implemented)

- An instruction that publishes and states the main line of a configured family gets one `DERIVED` entry for each
  planned alternate line. S13 finds the market of a line or creates it (`markets:create`); the request hash stays that
  of the caller's command, and a repeated key asks no owner again.
- A derived entry names no model version: S12 takes that of the main line when the model is the same, otherwise the
  newest approved, unexpired version that covers the current fixture revision.
- Lines that pricing refuses are left out of the answer. Members of the family that the new calculation does not
  contain are sent to S14 as withdrawn.
- Odds are stated for the main line only (`NOT_THE_MAIN_LINE`), and a move states the new main line only: the line
  it leaves is calculated like the others. One line of a family per instruction
  (`FAMILY_ONE_MAIN_LINE`).
- A lock on any line of a family refuses a followed instruction for the whole family.

## Publication of derived lines (implemented)

- A derived price is published only in the generation of the main line version that shaped it
  (`MAIN_NOT_OFFERED`).
- When the offer of a main line stops being open (superseded, suspended, closed, expired, invalidated or
  distrusted), its derived lines are suspended with cause `MAIN_NOT_OFFERED` in the same transaction.
- A derived line published beside a main line that a trader holds is published suspended. It comes back with the
  next publication; resuming the main line does not reopen it, and it cannot be resumed while the main line is not
  offered.

## Automatic recalculation

A worker of S13 calculates the families of an event again when, compared with what was **last published**, the pricing
policy, the covering model version of a price, or the version of a family configuration differs, or when a model has
come to cover a family none of whose lines was priced. Draft versions of a model or policy are not seen.

It starts only from prices that were published and still stand:

- a main line is restated only if S12 still holds exactly the published version and it has not expired. A preview, a
  price whose publication was refused, or a lapsed price is left to its trader;
- a model main line is calculated again with the covering version;
- any other main line is carried over with its expiry, under the same policy only. A provider quote or a typed price is
  never stated again, so under another policy it lapses;
- a derived line whose main line is not restated is withdrawn.

It acts only while the author of each family configuration may still publish, and no member is locked. The
publication records the configuration version and author used, and both are checked again, with the locks, before
pricing and before sending. A change is asked for once when it was applied, whatever lines were refused, and at most
three times when an owner refused it. A refusal by S14 after S12 has priced leaves a price that was never published, so
it is not tried again: the offers stay down until a trader or a new quote states the price. A pass has a time limit, and the three workers of S13 do not share a thread.

## What publication tells of a family

An offer of a line states `line`, and a derived one `mainMarketId`, in the facts, the S14 snapshot and the S35 market
view. The main line of a family is the offer that the others name.
