# S33 — reporting

**Design only** | Operations and read models | P0/P1

Source: Backend Architecture and Microservices v0.1 (03), §5, S33; functional mapping [D34](../../docs/domains/d34.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own reproducible KPIs, reporting, regulatory exports and lineage.

## Architecture profile
**Simplified Architecture / CQRS / Orchestration** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: CQRS, event projections. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
ReportDefinition; ReportRun; KPIProjection; RegulatoryExport; EvidenceManifest; ProjectionCheckpoint.

Private logical DB: `db_reporting`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: BuildReport; RebuildProjection; ExportEvidence; GetKPIReport.

Published events: ReportGenerated; RegulatoryExportCompleted; ProjectionLagWarning.

Collaborators: all canonical owners; reconciliation. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Explicit cutoff, lag and metric definitions; financial reports reconcile to Ledger; version corrections.

Missing events mark output incomplete; rebuild from authorized snapshots/events.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
