# S32 — operations

**Design only** | Operations and read models | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S32; functional mapping [D33](../../docs/domains/d33.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own operator cases, maker-checker, approvals and operational audit trail.

## Architecture profile
**Moderate DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: workflow, command CQRS, audit. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
BackofficeCase; ApprovalRequest; ApprovalDecision; OperatorAction; AuditRecord; RoleScopeSnapshot.

Private logical DB: `db_operations`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: RequestManualAction; ApproveAction; RejectAction; ExecuteApprovedAction; ViewAuditTrail.

Published events: ApprovalRequested; ApprovalGranted; ApprovalDenied; ManualActionExecuted.

Collaborators: identity; tenancy-policy; official-results; trading-operations; compliance; cashier; settlement. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Protected actions cannot self-approve; owner service revalidates; preserve command evidence.

Remote timeout remains PENDING_CONFIRMATION, never falsely completed.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
