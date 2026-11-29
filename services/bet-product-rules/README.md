# S15 — bet-product-rules

**Design only** | Wagers and risk | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S15; functional mapping [D17](../../docs/domains/d17.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own versioned bet types, compatibility, payout functions and pay tables.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: deterministic functional rules. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
BetTypeDefinition; PayoutRule; CombinationPolicy; RuleVersion; PayTable; CompatibilityMatrix.

Private logical DB: `db_bet_product_rules`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: RegisterBetType; PublishRuleVersion; EvaluateStructure; ResolvePayoutRule; RetireRuleVersion.

Published events: BetTypeRulePublished; PayoutTableChanged; BetTypeDisabled.

Collaborators: market-catalog; wager-order; bet-quote; exposure-risk; settlement. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Same versioned payoff semantics for risk and settlement; no unaudited scripts; snapshot rule and table.

Unvalidated or missing payout rule disables affected products.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
