# S21 — promotions

**Design only** | Wagers and risk | P1

Source: Backend Architecture and Microservices v0.1 (03), §5, S21; functional mapping [D23](../../docs/domains/d23.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own promotion offers, tokens, eligibility, budget and versioned boost terms.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: resource reservations, outbox. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
Promotion; OfferRule; PromoToken; BudgetBucket; PromoReservation; Redemptions.

Private logical DB: `db_promotions`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: PublishOffer; ReserveToken; CommitToken; ReleaseToken; CalculateBoostTerms.

Published events: PromotionPublished; TokenReserved; TokenRedeemed; PromotionBudgetExhausted.

Collaborators: bet-quote; wager-order; exposure-risk; settlement. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
One redemption, budget/stake/upside cap, effective payout and policy version; no retroactive change.

If budget uncertain, reject or requote only with consent; never silently remove benefit.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
