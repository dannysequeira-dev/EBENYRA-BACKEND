# S12 — pricing-engine

**Built for development use (Spec 011 T202–T206): synthetic calculation only** | Markets and pricing | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S12; functional mapping [D13](../../docs/domains/d13.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own price versions, margins, odds ladders, push-aware derivatives and approved pricing strategies.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: pure mathematics, immutable snapshots. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
PricingRequest; ProbabilitySnapshot; PricingPolicySnapshot; PriceBook; PriceVersion; PricingExplanation.

Private logical DB: `db_pricing_engine`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: CalculatePrice; DeriveMarketPrices; PublishPriceVersion; RepriceFromReference; ValidateMarginBand.

Published events: PriceVersionPublished; PricingRejected; DerivedMarketsRepriced.

Collaborators: probability-model; market-catalog; tenancy-policy; trading-operations; market-publication. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Publish coherent atomic selection batches; validate post-rounding margin; record strategy/model/policy/source; no historical repricing.

Reject invalid prices; signed manual prices still require validation.

## Implemented (Spec 011)
Internal API under `/internal/v1`: `POST`/`GET /pricing-policies`, `POST /price-calculations`, `GET /prices/{marketId}`
with `/versions/{version}` and `/history`. Permissions `prices:read`, `prices:calculate`, `prices:policy`.

- A calculation prices 1 to 50 defined markets of one profile. All are written under one generation with their
  `PriceVersionPublished` facts, or none is, except that a line of a family may be left out. A refusal keeps one record and a `PricingRejected` fact per command payload, market and code.
- `DERIVED` prices a line of a total or spread family from the model calibrated to a main line of the same
  calculation, within the policy's `maxCalibrationShift`. A line that cannot be supported is left out, recorded and
  listed as refused; the main line still prices.
- `CARRIED` writes a current price again without renewing it, under the same policy only. A derived price is carried only
  together with its main line, and is never a main line itself.
- Strategies `MODEL`, `REFERENCE`, `MANUAL`, `MANUAL_ONE_SIDE`, `DERIVED` and `CARRIED`; rules `TOTAL`, `SPREAD`, `THREE_WAY`,
  `DRAW_NO_BET`, `DOUBLE_CHANCE` and `MANUAL_PARTITION`, over the joint count distribution of one S11 version.
- A template revision is priced only when the policy registers its rule and counted statistic. Roles are derived
  from the market definition; the request states neither. A request pins the policy version and market revision.
- One calculation uses one model version. Coherence between separate calculations is not checked, and the family is
  the list the caller sends.
- The move limit is per version: it does not bound a first price or several small steps.
- Every price is made for the current revision of its fixture, read from the event owner with `events:read`
  (`EBENYRA_EVENTS_URL`, `EBENYRA_EVENTS_TOKEN`). The model must cover that revision; a carried or one-side price stays
  within the revision it was made for, and the publication service refuses any other.
- Calculation is not publication. The facts are relayed only where a broker is configured, which the sandbox is not.

Not implemented: receipts for policy commands (the expected version guards them), effective dates of policies, a read
of refusals over HTTP, player or time-window scenarios (manual partition only), and any check
that a stated reference really comes from the named source. A reference states its quote time and line, which the
service cannot verify.

Also deferred against `contracts/pricing.md`: policy allow lists by market or evaluator beyond the registered
templates, a line increment or minimum line, a configurable family size, a read of an earlier policy version, a
calculation receipt read, batch evidence of actor, reason, instruction identity, target margin and pre-rounding
factors (actor and reason are on the command row), generation facts with member versions or a generation-ready fact,
and records of refusals raised before the command is validated or caused by an unavailable owner. Owner reads run one
after another under a 30 second deadline; a response body has no size cap. `profileId` has no owner before S13.

Open from review, to decide before S13, S14 or S35 consume prices:

- One calculation may mix a model price with stated prices; only the model ones are coherent with each other.
- Home and away of a model are what its author typed. Checking them against the fixture is the approver's duty.
- That a template registered as a manual partition is exclusive and complete is the registrant's duty.
- A total of one side can only be registered as a manual partition.
- A selection priced without a model that names a participant or a covering side carries no role.
- A refusal that cannot be recorded is not counted in a metric.

`GET /internal/v1/price-generations/{generationId}` answers every price of one calculation.

A command key has one outcome: the generation it wrote or the refusal that ended it. A new attempt after a refusal
needs a new key. A refusal that cannot be recorded is answered as retryable.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
