# Baseline evidence

Commit `f8f54e0fc1bcf7a320b2608e1122d2a3127922cd`, clean tree, recorded on 2026-12-13 before any change.

| Command | Result |
|---|---|
| `sh scripts/check-local.sh` | exit 0, "Available local quality gates passed", Maven total 19:28 |
| `sh scripts/check-images.sh` | exit 0, "Image gate passed": smoke checks, coordinated disaster-recovery drill, per-database restore drill (wallet 11, ledger 6, transactions 16, reconciliation 9 tables identical), SIGTERM drain, no fixable HIGH or CRITICAL finding, SBOMs |

## Executed tests (local gate), 0 failures, 0 errors, 0 skipped

| Module | Tests |
|---|---|
| libs/money | 18 |
| libs/platform | 103 |
| services/wallet | 15 |
| services/ledger | 19 |
| services/transactions | 93 |
| services/reconciliation | 112 |
| services/recovery-control, unit | 158 |
| services/recovery-control, integration | 202 |
| tests/architecture | 126 |
| tests/financial-e2e | 389 |
| **Total** | **1235** |

[`test-method-inventory.txt`](test-method-inventory.txt) lists the annotated test methods by file;
[`flyway-sha256.txt`](flyway-sha256.txt) records the checksums of the 57 migration files.
