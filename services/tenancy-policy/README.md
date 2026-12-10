# S01 — tenancy-policy

**Design only** | Governance and identity | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S01; functional mapping [D01](../../docs/domains/d01.md), [D05](../../docs/domains/d05.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own tenant, operator, book, brand, jurisdiction binding and effective policy versions.

## Architecture profile
**Moderate DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: versioned configuration, outbox. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
Tenant; Operator; Book; Brand; JurisdictionBinding; PolicyBundle; OverrideApproval.

Private logical DB: `db_tenancy_policy`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: CreateBook; BindJurisdiction; PublishPolicyVersion; ResolveEffectivePolicy; SuspendBook.

Published events: BookActivated; BookSuspended; PolicyVersionPublished; JurisdictionChanged.

Collaborators: identity; operations. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Explicit inheritance and precedence; version, effective time, author and reason; never mutate accepted terms.

Missing mandatory policy blocks affected activity. A new book cannot accept until configured.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
