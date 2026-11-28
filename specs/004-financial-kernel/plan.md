# F2A — financial kernel — implementation plan
Status: proposed; do not implement until approved.

1. Haiku reader inventories affected cards and contracts; identify dependencies (002) and missing decisions (S24–S29; S27 sandbox stub only; ADR-002/006/007/017).
2. Opus architect produces final contract, data ownership, threat/failure analysis and ADR acceptance evidence; define migration and rollback before writes.
3. Sonnet implements only approved tasks in dependency order. Use local tests and sandbox fixtures; no real credentials or production deployments.
4. Verify: Balanced journals per currency; one economic effect for duplicate request; no overspend under concurrency; crash after each step recovers or compensates; discrepancies visible and block affected operation.
5. Review: Independent finance/security review; never imply distributed ACID.

Rollback: preserve authoritative data, disable new affected operations, retain prior compatible contracts/artifacts, recover pending operations and reconcile before resume; never delete accepted financial facts. For documentation-only evaluation revert proposal changes through PR. Record actual check commands, results, defects, version and reviewer.
