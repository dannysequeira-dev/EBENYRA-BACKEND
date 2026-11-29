# S11 — probability-model

**Design only** | Markets and pricing | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S11; functional mapping [D12](../../docs/domains/d12.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own model families, parameters, calibration, validation and backtest evidence.

## Architecture profile
**Hexagonal / Functional Core / Adapters** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: mathematical kernel, versioning. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
ModelDefinition; ParameterSet; CalibrationRun; ModelArtifactRef; ValidationReport; ModelVersion.

Private logical DB: `db_probability_model`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: RegisterModel; CalibrateParameters; ValidateModel; ApproveModelVersion; GetModelSnapshot.

Published events: ModelVersionApproved; CalibrationFailed; ModelRetired.

Collaborators: sports-catalog; official-results; trading-operations; pricing-engine. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Approve only validated model versions with assumptions and coverage; sport-specific suitability; no commercial margins here.

Use explicitly authorized manual/reference strategy or suspend dependent offers when insufficient.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
