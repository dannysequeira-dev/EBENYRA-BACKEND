# S18 — operational-limits

**Design only** | Wagers and risk | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S18; functional mapping [D20](../../docs/domains/d20.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own operational limits, cascading policy, factors, overrides and absolute caps.

## Architecture profile
**Moderate DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: versioned rule resolution. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
LimitPolicy; LimitOverride; LimitResolution; HardCap; LimitVersion; OverrideWindow.

Private logical DB: `db_operational_limits`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: PublishLimitPolicy; AddLimitOverride; ResolveEffectiveLimits; RevokeOverride.

Published events: LimitPolicyPublished; HardCapChanged; OverrideExpired.

Collaborators: tenancy-policy; player-trading-risk; responsible-gaming; exposure-risk; bet-quote. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Explicit precedence and hard caps at final stage; no override of capital, jurisdiction or protection.

Missing critical limit fails closed, not optimistic max stake.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
