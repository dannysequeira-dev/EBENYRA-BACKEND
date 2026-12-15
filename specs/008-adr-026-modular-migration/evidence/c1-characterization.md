# C1 characterization evidence

Test-only checkpoint, run against the unchanged production code of `f8f54e0`.

| Test | Pins |
|---|---|
| `HttpContractCharacterizationIT` | status and body of 268 requests to wallet, ledger, transactions and reconciliation |
| `PersistedContractCharacterizationIT` | outbox rows, wallet command receipts, intent decisions, step receipts |
| `ServiceInventoryCharacterizationIT` | `com.ebenyra` bean names, flags and filter order; `ebenyra.*` meters |
| `FlywayHistoryTest` | the 57 migrations by `db/<service>/<file>` and SHA-256 |
| `JdbcIntentDecisionsStatusTest` | stored status to error kind mapping |
| `FingerprintVectorTest` | `RequestHash`, `DerivedId` and digest outputs on fixed inputs |

Goldens are under `tests/financial-e2e/src/test/resources/goldens/` and are compared by default;
`-Debenyra.goldens.write=true` rewrites them and must not be used to make a migration pass.

## Not covered here

| Case | Existing coverage |
|---|---|
| Quarantine lift success and lift refusals | `QuarantineLiftEndToEndIT`, `QuarantineLiftServiceTest`, `QuarantineLiftDatabaseIT` |
| Receipt identity `UNRECORDED` | `OwnerReceiptReadIT` |
| `CURRENCY_MISMATCH`, `LIMIT_NOT_CONFIGURED` | not reachable with the only currency; not checked |
| `SAME_PRINCIPAL`, `RECEIPT_IDENTITY`, reconciliation 403 for a missing permission | not checked over HTTP here |
| Instant values and recovery epoch values | replaced by placeholders, not compared |

## Observed behaviour, pinned as it is (outside this migration)

- A row lock that is not granted in time is answered 500 `UNKNOWN` rather than 503 `UNAVAILABLE`.
  Seen for a wallet hold and for a cancellation; cause not investigated. Needs its own decision.
- A resume request on a finished operation answers 404 `NOT_FOUND`.
- A 21-digit amount answers `INVALID_AMOUNT`, not `AMOUNT_OUT_OF_RANGE`.

## Commit gate

The commit `4744b25` passed the local gate (exit 0; architecture 128 tests, financial E2E 400).
