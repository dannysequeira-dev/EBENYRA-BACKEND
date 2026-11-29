# S13 — trading-operations

**Design only** | Markets and pricing | P0/P1

Source: Backend Architecture and Microservices v0.1 (03), §5, S13; functional mapping [D14](../../docs/domains/d14.md), [D15](../../docs/domains/d15.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own trader instructions, follow/lock, main line movement, manual overrides, circle overlays and line profiles.

## Architecture profile
**Moderate DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: workflow, outbox. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
TradingInstruction; FollowRule; ManualOverride; LineProfile; ProfilePriceRule; TradingApproval; TraderAction.

Private logical DB: `db_trading_operations`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: MoveMainLine; SetOddsOverride; SetFollowRule; AssignLineProfile; SuspendTrading; ApproveHighRiskOverride.

Published events: TradingInstructionCreated; LineProfileChanged; MainLineChanged; TradingSuspensionRequested.

Collaborators: pricing-engine; market-publication; player-trading-risk; operations; operational-limits. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
MAIN profile differs from main line; new point line has distinct market identity; reason, expiry and approval; no hard-cap bypass.

Reject incomplete instructions; never publish partially applied changes.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
