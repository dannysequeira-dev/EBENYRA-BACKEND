# S13 — trading-operations

**First slice built for development use (Spec 011 T303)** | Markets and pricing | P0/P1

Source: Backend Architecture and Microservices v0.1 (03), §5, S13; functional mapping [D14](../../docs/domains/d14.md), [D15](../../docs/domains/d15.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own trader instructions, follow/lock, main line movement, manual overrides, circle overlays and line profiles.

## Architecture profile
**Moderate DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: workflow, outbox. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
TradingInstruction; FollowRule; ManualOverride; LineProfile; ProfilePriceRule; TradingApproval; TraderAction.

The sandbox schema is `db/trading_operations`; production storage decisions remain open.

## Semantic contracts
Commands/queries: MoveMainLine; SetOddsOverride; SetFollowRule; AssignLineProfile; SuspendTrading; ApproveHighRiskOverride.

Published events: TradingInstructionCreated; LineProfileChanged; MainLineChanged; TradingSuspensionChanged.

Collaborators: pricing-engine; market-publication; player-trading-risk; operations; operational-limits. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
MAIN profile differs from main line; new point line has distinct market identity; reason, expiry and approval; no hard-cap bypass.

Reject incomplete instructions; never publish partially applied changes.

## Implemented (Spec 011)
Internal API `/internal/v1/trading`: `POST /instructions` (SET_MARKET_PRICES, ADJUST_SELECTION_ODDS,
SET_MODEL_STRATEGY), `GET /instructions/{id}`, `GET /history` by market. An instruction is recorded, S12 is asked
under a key derived from it, and it becomes CALCULATED or REJECTED. While the outcome is unknown it stays RECEIVED
until the same request is repeated.

Open limits: the actor is the workload, not a person; the odds that were written are held only by S12; transitions
keep a correlation id only when the request has one.

Not tested: overlapping attempts of one key, database guards, foreign-scope reads and the input bounds.

Derivative families are described in `specs/011-odds-pricing-realtime/contracts/derivative-families.md` and operated as in
`docs/operations/odds-pricing-realtime.md`. Line profiles and the history by market, event, profile, source and
period are built.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.

Publication (T305, first part): an instruction that names `eventId` and `expectedBoardRevision` is priced and then
published as `PUBLICATION_PENDING`, and settled as `APPLIED` or `FAILED` with the publication owner's code. One
instruction is in flight per profile and event, and a market published before must be priced again or named in
`withdrawnMarketIds`. While an owner gives no answer the instruction stays open and holds the event; repeating it with
the same key resumes it, and so does a worker: a priced instruction is published however long it takes, one not yet
priced only within five minutes of being received and ended as
`EXPIRED_UNPRICED` afterwards. The alert `TradingPublicationStuck` watches the oldest. 

Publishing needs `trading:publish` besides `trading:instruct`. Limits: prices that were written for an instruction that
is then refused as `EVENT_MISMATCH` or fails stay the current ones in pricing. After a restore of this database, or a
publication made directly in S14, the remembered markets can be out of date, so a market can be taken down without
`INCOMPLETE_FAMILY`; this removes offers and never opens one. There is no operator release of a held event yet.

Main line: a `MOVE_MAIN_LINE` instruction names the market moved from, the target and the pointer revision seen. Both
must be lines of one family (event, template, period and every specifier but `line`), the target is priced and published
by the same instruction, and the pointer moves only when that succeeds (`MainLineChanged`). `GET
/internal/v1/trading/main-lines` reads it. The first publication of a configured family records its stated line as
revision 1, so a later move names it. The request that publishes prices states the main line of each family it prices;
S14 keeps it with the offers and the player view takes line roles from it.

Limits of the pointer: a later instruction can withdraw the main-line market, and a
target held by a trader is published suspended, so a reader must check the offer's state. Prices written for an
instruction that ends as `EXPIRED_UNPRICED` after an answer was lost stay current in pricing.

Locks: `POST /locks` locks or unlocks one market of a profile until a bounded expiry, with the expected revision and a
reason; `GET /locks` reads it. A lock stops followed prices only. It bypasses no price limit, suspension or safety rule,
and after it ends only inputs observed later are used. The answer names an instruction that was in flight; one already
sent to the publication owner can still be applied.

Following: `POST /follow-rules` versions a rule per profile and event that names every controlled market, its revision,
its source (a provider stream, or a profile of a book in the same tenant) or a model, the policy version and an expiry.
A worker polls bounded batches and makes one `FOLLOW_SOURCE` instruction for all markets, under a key derived from the
rule version and its inputs; it is priced and published like any other. It acts only on inputs newer than what it used,
than any trader instruction for those markets and than any lock. Otherwise the reason is recorded (`GET /follow-rules`).
A book rule may not follow a profile that follows a book, so there are no cycles. A rule works only while its author
still holds the grants and books it needs, and until it expires or is replaced. An input set is tried once: after a refusal the next provider
update is awaited. DECIMAL proposals and one-side source changes are not followed, and a followed price that its own
book no longer offers, or a proposal that has expired, is not passed on. The lock, the rule and its author's grants are
asked again before every pricing call and before every send. A publication that was already sent and is now refused is
withdrawn at S14 under its key; if the first send had succeeded, it stays applied. A lock set while pricing is running
can leave a newer price version in S12 that was never published; with a broker that version also takes down the offer
it supersedes. A lock set just after a first send was permitted does not stop that send. A price a follower already
published is not lowered when its leader's offer goes down or a proposal expires: it stays until its own expiry.

Reads for following use this service's own credential: `feed:read` (S08), `prices:read` (S12), `board:read` (S14).

