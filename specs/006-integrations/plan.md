# F3 — provider integrations and extended operations — implementation plan
Status: proposed; do not implement until approved.

1. Haiku reader inventories affected cards and contracts; identify dependencies (005) and missing decisions (S08/S20/S21/S27/S30, S13 extensions; ADR-003/005/009/010/011/015).
2. Opus architect produces final contract, data ownership, threat/failure analysis and ADR acceptance evidence; define migration and rollback before writes.
3. Sonnet implements only approved tasks in dependency order. Use local tests and sandbox fixtures; no real credentials or production deployments.
4. Verify: Replay/duplicate callbacks idempotent; stale feed affects only dependent markets; provider secrets isolated; reconciliation, licensing and protection checked.
5. Review: Provider specs and actual certification remain outstanding; no vendor invented.

Rollback: preserve authoritative data, disable new affected operations, retain prior compatible contracts/artifacts, recover pending operations and reconcile before resume; never delete accepted financial facts. For documentation-only evaluation revert proposal changes through PR. Record actual check commands, results, defects, version and reviewer.
