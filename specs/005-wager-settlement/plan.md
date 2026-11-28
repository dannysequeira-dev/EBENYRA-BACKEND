# F2B — synthetic wager and settlement — implementation plan
Status: proposed; do not implement until approved.

1. Haiku reader inventories affected cards and contracts; identify dependencies (003 + 004) and missing decisions (S15–S19, S22, S28–S29, S33; ADR-002–007/010/017).
2. Opus architect produces final contract, data ownership, threat/failure analysis and ADR acceptance evidence; define migration and rollback before writes.
3. Sonnet implements only approved tasks in dependency order. Use local tests and sandbox fixtures; no real credentials or production deployments.
4. Verify: Expired quote cannot accept; duplicate/timeout recovers same intent; no acceptance without receipts; concurrent limits cannot overcommit; official result replay no duplicate payout; correction linked and reconciled.
5. Review: Risk reviewer independently verifies payoff and reservations; operator and security review.

Rollback: preserve authoritative data, disable new affected operations, retain prior compatible contracts/artifacts, recover pending operations and reconcile before resume; never delete accepted financial facts. For documentation-only evaluation revert proposal changes through PR. Record actual check commands, results, defects, version and reviewer.
