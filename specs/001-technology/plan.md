# Phase 001 — technology and ADR preparation — implementation plan
Status: proposed; do not implement until approved.

1. Haiku reader inventories affected cards and contracts; identify dependencies (Phase 000) and missing decisions (ADR-013–016; dependencies ADR-001/002/005/006/008/010/011/015/017).
2. Opus architect produces final contract, data ownership, threat/failure analysis and ADR acceptance evidence; define migration and rollback before writes.
3. Sonnet implements only approved tasks in dependency order. Use local tests and sandbox fixtures; no real credentials or production deployments.
4. Verify: Reproducible benchmark protocol; accepted stack ADR; explicit remaining blockers and F0 scope.
5. Review: Architect and security reviewer; no fabricated measurements.

Rollback: preserve authoritative data, disable new affected operations, retain prior compatible contracts/artifacts, recover pending operations and reconcile before resume; never delete accepted financial facts. For documentation-only evaluation revert proposal changes through PR. Record actual check commands, results, defects, version and reviewer.
