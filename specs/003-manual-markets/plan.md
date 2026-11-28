# F1 — manual event and market vertical slice — implementation plan
Status: proposed; do not implement until approved.

1. Haiku reader inventories affected cards and contracts; identify dependencies (002) and missing decisions (S09–S14, S35; ADR-003/004/010/015).
2. Opus architect produces final contract, data ownership, threat/failure analysis and ADR acceptance evidence; define migration and rollback before writes.
3. Sonnet implements only approved tasks in dependency order. Use local tests and sandbox fixtures; no real credentials or production deployments.
4. Verify: Fixture and market publish via authorized operator; stale updates rejected; projection catches up; suspended market unavailable for quote; source provenance auditable.
5. Review: Operator and risk reviewer validate source authority and market version consistency.

Rollback: preserve authoritative data, disable new affected operations, retain prior compatible contracts/artifacts, recover pending operations and reconcile before resume; never delete accepted financial facts. For documentation-only evaluation revert proposal changes through PR. Record actual check commands, results, defects, version and reviewer.
