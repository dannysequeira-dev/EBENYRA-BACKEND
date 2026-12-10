# Release gates: sandbox to real-money
No real-money permission is granted by documentation or investor funding. Default all environments to synthetic funds, isolated credentials and disabled production payment/wager capabilities.

| Gate | Required evidence | Accountable role (assign named owner before release) |
|---|---|---|
| G0 Architecture | accepted ADRs, contract and threat model; pinned dependencies | technical owner |
| G1 Sandbox | manual fixture → publish → quote → accept synthetic funds → result → settlement → reconciliation, with crash/replay and frontend recovery | engineering + QA |
| G2 Operational | trained staff, least privilege, MFA, maker-checker, escalation, stop/suspend controls, audit and reconciliation runbooks, tested restore | operations + security |
| G3 Financial | independent accounting/math review, exact rounding, concurrent spending, payout/correction and orphan recovery proof | finance + risk |
| G4 Legal/protection | jurisdiction-specific licensing, certification where applicable, age/KYC/AML, geolocation where required, self-exclusion, limits, privacy/retention and approved house rules | qualified legal/compliance |
| G5 Providers | contracted source/PSP, callback verification, settlement/cashier reconciliation, vendor and data rights review | partnerships + finance |
| G6 Production | independent security tests, capacity/failover, SLO/RTO/RPO, on-call, incident/rollback evidence, documented sign-off | release owner |

Any unmet mandatory gate blocks launch. No pilot real money or exception by feature flag alone. Rollback: stop new acceptance/deposits where required, preserve status lookup and outstanding obligations, drain/recover sagas, reconcile, restore verified compatible version. Never erase accepted tickets or journals. Track each gate with owner, date, artifact link, reviewer, pass/fail and remaining defects.

The open items below G3 and G6 for the recovery and financial foundation are listed in [release-blockers.md](release-blockers.md).
