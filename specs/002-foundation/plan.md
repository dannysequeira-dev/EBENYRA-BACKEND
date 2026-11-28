# F0 — governance and platform foundation — implementation plan
Status: proposed; do not implement until approved.

1. Haiku reader inventories affected cards and contracts; identify dependencies (001) and missing decisions (S01–S07, S31–S32, S34 as needed; ADR-001/005/008/010/011/013–016).
2. Opus architect produces final contract, data ownership, threat/failure analysis and ADR acceptance evidence; define migration and rollback before writes.
3. Sonnet implements only approved tasks in dependency order. Use local tests and sandbox fixtures; no real credentials or production deployments.
4. Verify: Cross-tenant access denied; OIDC linking and recovery tests; unavailable eligibility fails closed; each DB restore; correlated Grafana telemetry.
5. Review: Security reviewer signs trust boundary; operator reviewer checks manual workflow.

Rollback: preserve authoritative data, disable new affected operations, retain prior compatible contracts/artifacts, recover pending operations and reconcile before resume; never delete accepted financial facts. For documentation-only evaluation revert proposal changes through PR. Record actual check commands, results, defects, version and reviewer.
