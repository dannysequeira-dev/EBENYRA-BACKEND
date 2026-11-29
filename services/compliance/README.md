# S04 — compliance

**Design only** | Governance and identity | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S04; functional mapping [D04](../../docs/domains/d04.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own age, identity, KYC/AML, jurisdiction and required verification decisions.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: workflow state machine, anti-corruption layer. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
VerificationCase; VerificationEvidenceRef; ComplianceDecision; AMLCase; ScreeningResult; Restriction; ExpiryPolicy.

Private logical DB: `db_compliance`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: StartVerification; RecordEvidence; ApproveVerification; RejectVerification; ReviewAMLCase; GetBlockingDecision.

Published events: KYCApproved; KYCRejected; ComplianceRestrictionApplied; ComplianceRestrictionLifted.

Collaborators: identity; player-account; tenancy-policy; operations. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Decisions have evidence, validity and reason; legal restrictions override commercial pricing and VIP; data minimization.

Unavailable or expired mandatory verification fails closed.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
