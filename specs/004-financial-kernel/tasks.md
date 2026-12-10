# F2A — financial kernel — task checklist
Status: in progress. Checked items are verified by local tests for synthetic funds only. Evidence: [implementation progress](../../docs/delivery/implementation-progress.md).

- [x] 004-financial-kernel-00 Confirm scope, dependencies and required ADR acceptance.
- [x] 004-financial-kernel-01 Agree chart of accounts, rounding and synthetic funding policy.
- [x] 004-financial-kernel-02 Design durable saga decision and fencing protocol; resolve Wallet/Ledger conflict.
- [x] 004-financial-kernel-03 Implement isolated Wallet/Ledger/Transactions storage and commands.
- [ ] 004-financial-kernel-04 Implement synthetic cashier and adapter contracts.
- [x] 004-financial-kernel-05 Implement reconciliation by operation IDs and journal totals.
- [ ] 004-financial-kernel-06 Add property/concurrency/crash/replay/restore tests. _Partial: property, concurrency, abrupt termination, replay and single-instant restore with unfinished operations pass. Restore of databases taken at different instants has no policy and can duplicate money (FH-1 in implementation progress)._
- [ ] 004-financial-kernel-07 Review financial evidence before allowing F2B integration.
- [ ] 004-financial-kernel-90 Independent review, evidence and rollback verification.
- [ ] 004-financial-kernel-99 Owner approval of slice exit; update roadmap and linked contracts.

## Mandatory additions
- [ ] F2A-C01 Deliver cashier deposit/withdrawal/status/history and fee contract with synthetic provider.
- [x] F2A-C02 Deliver opaque reservation references, exact finalization amounts and idempotent cancellation/recovery.
- [ ] F2A-C03 Deliver authorized transaction ticker snapshot and WebSocket events without exposing secrets.
- [ ] F2A-C04 Test duplicate/late/partial settlement, concurrent withdrawal/reserve, crash, replay and reconciliation. _Covered for synthetic funds; partial loss is disabled and tested as refused; there is no late-settlement expiry path because reservations do not expire._
