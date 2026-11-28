# Backend implementation blueprint
Status: proposed for owner review; no runtime or ADR approval implied. Baseline: Phase 000 and the 35 logical service cards.

Start with [Phase 001](../../specs/001-technology/spec.md), [technology decision proposal](technology.md), and [integration contract](integration-contract.md). Read the constitution and existing roadmap before execution. Each slice below includes spec, plan and tasks. Execute only after explicit approval of the relevant spec/plan and ADRs; tasks are not completed.

| Slice | Spec | Dependency | Evidence gate |
|---|---|---|---|
| F0 | [002-foundation](../../specs/002-foundation/spec.md) | 001 | isolated persistence, identity, policy, telemetry |
| F1 | [003-manual-markets](../../specs/003-manual-markets/spec.md) | F0 | publish and suspend manual markets |
| F2A | [004-financial-kernel](../../specs/004-financial-kernel/spec.md) | F0 | financial reconciliation and crash recovery |
| F2B | [005-wager-settlement](../../specs/005-wager-settlement/spec.md) | F1 + F2A | synthetic end-to-end wager and settlement |
| F3 | [006-integrations](../../specs/006-integrations/spec.md) | F2B | independently verified provider adapters |
| F4 | [007-advanced-commercial](../../specs/007-advanced-commercial/spec.md) | F2B, relevant F3 | certified product rule packs and B2B isolation |

F1 and F2A may proceed in parallel once F0 contracts stabilize. Prioritize one demonstrable synthetic vertical slice before breadth. No real money until [release gates](release-gates.md). F3/F4 are planning-level and require provider/product-specific child specs. No commercial deadline is asserted. Frontend has separate specs; coordinate via versioned contracts, not cross-repository changes.
