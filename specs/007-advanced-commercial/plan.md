# F4 — advanced product and commercial scale — implementation plan
Status: proposed; do not implement until approved.

1. Haiku reader inventories affected cards and contracts; identify dependencies (005 + applicable 006) and missing decisions (S15/S19/S21/S23 extensions; ADR-004/007/008/012).
2. Opus architect produces final contract, data ownership, threat/failure analysis and ADR acceptance evidence; define migration and rollback before writes.
3. Sonnet implements only approved tasks in dependency order. Use local tests and sandbox fixtures; no real credentials or production deployments.
4. Verify: Each product has explicit eligibility, payoff, void/push/correction and exposure tests; cashout/settlement exclusive; B2B isolation, version support and rollback proven.
5. Review: Scope-level roadmap only; exact rules, provider data and commercial terms remain unapproved.

Rollback: preserve authoritative data, disable new affected operations, retain prior compatible contracts/artifacts, recover pending operations and reconcile before resume; never delete accepted financial facts. For documentation-only evaluation revert proposal changes through PR. Record actual check commands, results, defects, version and reviewer.
