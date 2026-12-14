# C4 Wallet (S24) migration evidence

Structural change only. Wallet is `modular` in the registry and is no longer in `MAY_BE_LEGACY`.

## Modules

| Path | artifactId | Parent |
|---|---|---|
| `services/wallet` | `ebenyra-wallet-service` (aggregator) | root |
| `services/wallet/wallet-domain` | `ebenyra-wallet-domain` (aggregator) | root |
| `.../wallet-domain/wallet-domain-core` | `ebenyra-wallet-domain-core` | `build/pure-parent` |
| `.../wallet-domain/wallet-domain-service` | `ebenyra-wallet-domain-service` | `build/pure-parent` |
| `services/wallet/wallet-application` | `ebenyra-wallet-application` | root |
| `services/wallet/wallet-dataaccess` | `ebenyra-wallet-dataaccess` | root |
| `services/wallet/wallet-container` | `ebenyra-wallet` (only executable) | `services/parent` |

There is no messaging or integration module and no `dataaccess.wallet.repositories` package: the adapters hold the
SQL and there is no second responsibility to separate.

## Class mapping

All names are below `com.ebenyra.wallet`.

| Old | New |
|---|---|
| `WalletApplication` | `container.WalletApplication` |
| `config.WalletConfiguration` | `container.configuration.WalletConfiguration` |
| `domain.{Wallet, Hold, Movement, BalanceChange, StatusChange, HoldDecision}` | `domain.core.entities` |
| `domain.{Balance, CaptureTerms, Denial, HoldEnd, HoldState, MovementKind, OperationClaim, OperationEffects, Reason, ReleaseApproval, ReleaseRequest, WalletStatus}` | `domain.core.valueobjects` |
| `domain.WalletEvent` | `domain.core.events.WalletEvent` |
| `domain.{Amounts, WalletIdentity}` | `domain.core.policies` |
| `application.{WalletCommandService, WalletQueryService, FreezeReleaseService}` (classes) | interfaces in `domain.service.ports.input.service`, classes `...Impl` in `domain.service.services` |
| `application.{CommandResult, OwnerReceipt, WalletAudit, WalletHolds, WalletRecoveryEvidence, WalletView}` | `domain.service.dto.response` |
| `application.WalletPermissions` | `domain.service.dto.WalletPermissions` |
| `application.WalletViews`, the factories of `CommandResult`, `WalletQueryService#receiptOf` | `domain.service.mappers.{WalletViews, CommandResults}` |
| `application.port.{WalletRepository, WalletHistory, OperationClaims, StoredReceipts}` | `domain.service.ports.dataaccess` |
| `application.port.WalletEventPublisher` | `domain.service.ports.output.WalletEventPublisher` |
| `adapter.in.web.{WalletController, FreezeReleaseController}` | `application.rest.controllers` |
| `adapter.out.persistence.Jdbc*` | `dataaccess.wallet.adapters` |
| `adapter.out.outbox.OutboxWalletEventPublisher` | `dataaccess.outbox.OutboxWalletEventPublisher` |

New types:

- `domain.service.dto.command.CaptureAmounts`: the three amounts of a capture. Its constructor builds a
  `CaptureTerms`, so an invalid amount is still refused before an invalid recovery mode header is looked at.
  The use case builds the `CaptureTerms` it decides with.
- `WalletRecoveryEvidence.Operation`: the response form of `OperationEffects`, with the same components in the same
  order.
- `dataaccess.wallet.entities.{WalletAccountRow, FundHoldRow, HoldEndRow, WalletMovementRow, UnfreezeRequestRow}` and
  `dataaccess.wallet.mappers.WalletRowMapper`.

SQL text, lock order, conditional writes, row-count checks and the `UnitOfWork` boundaries are unchanged. Row values
are now read into a `Row` and mapped, and writes bind the fields of a `Row`.

## Beans

Names are unchanged. The wiring moved from component scanning to `@Bean` methods of `WalletConfiguration`.

| Bean name | Old simple type | New simple type |
|---|---|---|
| `walletCommandService` | `WalletCommandService` | `WalletCommandServiceImpl` |
| `walletQueryService` | `WalletQueryService` | `WalletQueryServiceImpl` |
| `freezeReleaseService` | `FreezeReleaseService` | `FreezeReleaseServiceImpl` |

`walletController`, `freezeReleaseController`, `jdbcWalletRepository`, `jdbcWalletHistory`, `jdbcOperationClaims`,
`jdbcStoredReceipts`, `outboxWalletEventPublisher`, `idempotentCommands`, `recoveryEpochFilter`,
`walletCredentialRules` (`@Lazy(false)`) and `walletConfiguration` keep name and type.
`OutboxWalletEventPublisher` lost `@Component`, which only served scanning. `@Repository` and `@RestController`
stay. The three rows above are the only golden change (`goldens/beans/wallet.json`, edited by hand).

## Files and resources

| Old | New |
|---|---|
| `services/wallet/src/main/resources/db/wallet/V*.sql` (10 files) | `services/wallet/wallet-container/src/main/resources/db/wallet/` (byte-identical) |
| `services/wallet/src/main/resources/wallet.yml` | `services/wallet/wallet-container/src/main/resources/wallet.yml` |
| jar `services/wallet/target/ebenyra-wallet-0.1.0-SNAPSHOT-exec.jar` | `services/wallet/wallet-container/target/` (same name) |

## Test relocation

| Old | New |
|---|---|
| `services/wallet/src/test/java/com/ebenyra/wallet/domain/WalletTest.java` | `services/wallet/wallet-domain/wallet-domain-core/src/test/java/com/ebenyra/wallet/domain/core/entities/WalletTest.java` |

Only the package and imports of `WalletTest` changed. `RegistryTest` cases that used `wallet` as the legacy example
now use `ledger`, and one case was added: `wallet` may not return to the legacy layout.

## Local note

The aggregator keeps the path of the former module. A `services/wallet/target` left by an earlier build makes SpotBugs
judge the old classes; delete it once after checking out this change. The gate builds from a copy without `target`.

## Results

Run on the working tree on top of `ed778e4`, not committed.

| Check | Result |
|---|---|
| `sh scripts/format.sh` | exit 0 |
| `mvn -DskipITs verify` in the Compose `test` service on the working tree | BUILD SUCCESS, 05:59 min; architecture tests 321 run, 0 failures |
| `docker compose run --rm test` (full run with integration tests) | BUILD SUCCESS, 20:56 min; 0 failures, 0 errors, 0 skipped, including 400 in `tests/financial-e2e` |
| `docker build -f services/wallet/Dockerfile .` | exit 0 |

The HTTP, persisted, meter and Flyway pins passed without a change. Not run: `sh scripts/check-local.sh`,
`sh scripts/check-images.sh` and the financial and security review (T4.5).

## Gates and independent review

- Commit `081747d`: local gate exit 0 (architecture 321 tests, financial E2E 400, no failures or skips); image gate
  exit 0 (smoke, coordinated disaster-recovery drill, per-database restore, SIGTERM drain, scans and SBOMs).
- Independent financial, security and recovery review against `f8f54e0`: no behavioural regression found.
- Follow-up from the review: the stored command receipt was still the HTTP response record (as before the
  migration). It is now `domain.service.dto.receipt.ReceiptDocument`, with the same component names, order and
  status names, mapped to `CommandResult` in the domain service. Ledger and Transactions follow this pattern.
- Unchanged and noted by the review: `JdbcWalletHistory.holds`, `permanentMovements`, `save(StatusChange)`,
  `findPendingRelease` and `approve` filter by identifier only; each caller has already passed a tenant-scoped
  lookup in the same transaction.
