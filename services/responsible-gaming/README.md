# S05 — responsible-gaming

**Design only** | Governance and identity | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S05; functional mapping [D04](../../docs/domains/d04.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own self-exclusion, cooling-off, protective limits and consumption windows.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: reservation concurrency, outbox. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
PlayerProtectionPlan; SelfExclusion; LimitWindow; ProtectiveLimit; RGReservation; ConsumptionJournal.

Private logical DB: `db_responsible_gaming`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: SetProtectiveLimit; SelfExclude; ReserveConsumption; CommitConsumption; ReleaseConsumption; GetRGDecision.

Published events: SelfExclusionStarted; ProtectiveLimitChanged; RGConsumptionCommitted; RGReservationExpired.

Collaborators: tenancy-policy; wager-order; cashier; reconciliation. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Serialize holds per player/book/window; immediate reductions and required cooling-off for increases; no administrative override.

Block affected operations if unavailable; recover orphan holds and missing consumption.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
