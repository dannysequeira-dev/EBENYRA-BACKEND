# C9 acceptance: test relocation, coverage comparison and recorded deviations

Baseline `f8f54e0`, compared with the test sources of `584c455`.

## 1. Coverage comparison

Method: every `.java` file below a `src/test` directory of both commits was read from Git; comments and string literals
were removed; each method carrying `@Test`, `@ParameterizedTest` or `@TestFactory` was taken as `file#method`. Run on
`f8f54e0` this reproduces [test-method-inventory.txt](test-method-inventory.txt) exactly (964 entries, none missing,
none extra). A current method matches a baseline one by class simple name and method name, counted as a multiset, so
that equal names in two services are not merged.

| Count | Value |
|---|---|
| Baseline methods (inventory) | 964 |
| Found under the same class simple name and method name | 961 |
| of these, in a file at the same path | 738 |
| of these, in a moved file | 223 (in 26 files) |
| Not found | 3 |
| Test methods now | 1022 |
| of these, not in the baseline | 61 |

### Methods not found

All three are gate tests of `ProductionArchitectureTest`, replaced at C3
([c3-gate](c3-gate.md#gate-test-relocation)).

| Baseline method | Replaced by |
|---|---|
| `theGateInspectsEveryProductionService` | `theGateInspectsEveryRegisteredModule`; directory registration is checked in `theRegistryAndTheReactorDescribeTheSameModules` |
| `layerRulesHoldForEveryService` | `layerRulesHoldForEveryPackageLayoutService` (moderate services), `modularRulesHoldForEveryModularService` (Rich services) and `crossCuttingRulesHoldForEveryService` |
| `remoteAdaptersRefuseOpenTransactions` | The same rule inside `layerRulesHoldForEveryPackageLayoutService`; `remoteClientsRefuseOpenTransactions` among the modular rules |

No method outside the architecture gate was lost.

### Moved files

The part before each space is the module; the part after it is the class below `com/ebenyra/` in its test sources.

| From | To | Methods |
|---|---|---|
| `libs/money` `money/MoneyTest` | `common/java/common-domain` `common/domain/money/MoneyTest` | 7 |
| `libs/platform` `platform/FenceCoordinatorTest` | `infrastructure/recovery-admission/java` `infrastructure/recoveryadmission/FenceCoordinatorTest` | 1 |
| `libs/platform` `platform/FenceMonitorTest` | `infrastructure/recovery-admission/java` `infrastructure/recoveryadmission/FenceMonitorTest` | 22 |
| `libs/platform` `platform/GateDatabaseTest` | `infrastructure/recovery-admission/java` `infrastructure/recoveryadmission/GateDatabaseTest` | 4 |
| `libs/platform` `platform/HttpFenceLeaseClientTest` | `infrastructure/recovery-admission/java` `infrastructure/recoveryadmission/HttpFenceLeaseClientTest` | 2 |
| `libs/platform` `platform/JdbcAdmissionGateTest` | `infrastructure/recovery-admission/java` `infrastructure/recoveryadmission/JdbcAdmissionGateTest` | 6 |
| `libs/platform` `platform/RecoveryEpochHeaderFilterTest` | `infrastructure/recovery-admission/java` `infrastructure/recoveryadmission/RecoveryEpochHeaderFilterTest` | 2 |
| `libs/platform` `platform/ServiceAuthFilterTest` | `infrastructure/platform/java` `infrastructure/platform/ServiceAuthFilterTest` | 10 |
| `libs/platform` `platform/core/FenceLeaseAdmissionTest` | `infrastructure/recovery-admission/java` `infrastructure/recoveryadmission/FenceLeaseAdmissionTest` | 2 |
| `libs/platform` `platform/core/LiftVerifierTest` | `common/java/common-recovery-trust` `common/recoverytrust/LiftVerifierTest` | 10 |
| `libs/platform` `platform/core/ReopeningVerifierTest` | `common/java/common-recovery-trust` `common/recoverytrust/ReopeningVerifierTest` | 20 |
| `libs/platform` `platform/core/SignedStatementTest` | `common/java/common-recovery-trust` `common/recoverytrust/SignedStatementTest` | 10 |
| `services/ledger` `ledger/application/JournalCommandServiceTest` | `services/ledger/ledger-domain/ledger-domain-service` `ledger/domain/service/services/JournalCommandServiceTest` | 9 |
| `services/ledger` `ledger/domain/JournalTest` | `services/ledger/ledger-domain/ledger-domain-core` `ledger/domain/core/entities/JournalTest` | 10 |
| `services/transactions` `transactions/adapter/out/http/HttpRecoveryEvidenceTest` | `services/transactions/transactions-integration` `transactions/integration/http/HttpRecoveryEvidenceTest` | 4 |
| `services/transactions` `transactions/adapter/out/http/HttpSagaStepsTest` | `services/transactions/transactions-integration` `transactions/integration/http/HttpSagaStepsTest` | 5 |
| `services/transactions` `transactions/application/MoneyServiceGuardTest` | `services/transactions/transactions-domain/transactions-domain-service` `transactions/domain/service/services/MoneyServiceGuardTest` | 1 |
| `services/transactions` `transactions/application/QuarantineLiftServiceTest` | `services/transactions/transactions-domain/transactions-domain-service` `transactions/domain/service/services/QuarantineLiftServiceTest` | 14 |
| `services/transactions` `transactions/application/QuarantineServiceTest` | `services/transactions/transactions-domain/transactions-domain-service` `transactions/domain/service/services/QuarantineServiceTest` | 9 |
| `services/transactions` `transactions/application/ReassertionServiceTest` | `services/transactions/transactions-domain/transactions-domain-service` `transactions/domain/service/services/ReassertionServiceTest` | 17 |
| `services/transactions` `transactions/application/UnfinishedOperationResolverTest` | `services/transactions/transactions-domain/transactions-domain-service` `transactions/domain/service/saga/UnfinishedOperationResolverTest` | 11 |
| `services/transactions` `transactions/domain/MoneyOperationTest` | `services/transactions/transactions-domain/transactions-domain-core` `transactions/domain/core/entities/MoneyOperationTest` | 7 |
| `services/transactions` `transactions/domain/OperationIdentityTest` | `services/transactions/transactions-domain/transactions-domain-core` `transactions/domain/core/policies/OperationIdentityTest` | 3 |
| `services/transactions` `transactions/domain/QuarantineTest` | `services/transactions/transactions-domain/transactions-domain-core` `transactions/domain/core/entities/QuarantineTest` | 3 |
| `services/transactions` `transactions/domain/UnfinishedClassifierTest` | `services/transactions/transactions-domain/transactions-domain-core` `transactions/domain/core/services/UnfinishedClassifierTest` | 19 |
| `services/wallet` `wallet/domain/WalletTest` | `services/wallet/wallet-domain/wallet-domain-core` `wallet/domain/core/entities/WalletTest` | 15 |

`HttpRecoveryEvidenceTest` of Reconciliation has the same simple name as the one of Transactions and did not move.

### What this comparison does not show

It compares method names, not bodies, assertions or parameterized case values. Body changes are described per
checkpoint: package, import and type name changes ([c4](c4-wallet.md), [c5](c5-ledger.md), [c6](c6-transactions.md)),
the message types in two tests ([c9-review-fixes](c9-review-fixes.md)) and the gate tests, whose C8 case changes are in
[c8-cleanup](c8-cleanup.md). The executed count went from 1235 at the baseline to 1499 at the last recorded full run;
neither figure is by itself proof of preserved coverage.

## 2. Recorded deviations and their disposition

The nine deviations recorded at `44ce7e5` and how Amendment 1 (owner message of 2026-12-15) closed them. Detail is in
[c10-lift-admission](c10-lift-admission.md), [c10-boundaries](c10-boundaries.md),
[c10-dependencies](c10-dependencies.md) and [c10-consistency](c10-consistency.md).

| # | Deviation | Disposition |
|---|---|---|
| 1 | `ReceiptDocument` in domain-service | Closed (`5099f89`). The stored document and its mapper are in `wallet-dataaccess`; domain-service owns the port `RecordedCommands` and the transport-neutral `CommandResult`. Receipt JSON, replay and order unchanged. |
| 2 | Application DTOs carry core types | Closed (`5099f89`). Application-level enums and views with identical constant names; gate rule `applicationContractsHideTheCore` has no exception list. Wallet's capture amounts are stated through a new input-port method so the error precedence is unchanged. |
| 3 | Loose semantic-package rule | Closed (`5099f89`). Exact packages of the standard; 12 violating placement fixtures. |
| 4 | Permission constants handled differently | Closed (`5099f89`). All three services use `domain.service.policies` (`WalletPermissions`, `MoneyPermissions`, `LedgerPermissions`) with the same strings. The package is recorded in the standard. |
| 5 | No narrow parents; every executable gets all infrastructure | Closed (`70e7842`) for the dependency model: `services/parent` declares no `com.ebenyra` module, each executable declares what it uses, adapters declare no Boot starters, and the gate refuses an inherited infrastructure dependency. Separate domain-service, adapter and container parents were not created: no shared configuration justifies them. Recovery Control lost its unused outbox module; its other dependencies are justified in c10-dependencies. |
| 6 | `UnitOfWork.call` not refused | Closed (`4172b91`). The fenced-write rule is an allow-list of admitted and read-only entry points; no exception. |
| 7 | `lift_epoch` not bound to the admitted epoch | Closed for the quarantine lift (`4172b91`): a new lift is written inside `admittedWith(LIFT, ...)` and compares the admitted incident and epoch with the signed request before any write. The race was reproduced first (a lift for incident B, epoch 3 was recorded under an admission of incident C, epoch 4). No schema change. A database-level check would need a forward migration and is not proposed. |
| 8 | Status-to-HTTP table copy in `IntentDecisionRowMapper` | Accepted limitation (owner). Its compatibility test stays; no HTTP dependency enters the domain. |
| 9 | Skills describe a legacy allowlist | Closed (T10.7). |

Deferred, outside the lift scope (reported, not changed): `QuarantineServiceImpl` and `ReassertionServiceImpl` also read
the epoch before admission and store it; `LIFT_NOT_STATED` is retryable even when the control plane refuses a
statement with a 4xx; the module graph does not restrict the external dependencies of dataaccess, messaging and
integration modules.

Authorized security change (Amendment 1): for a new quarantine lift the refusals `QUARANTINE_NOT_APPLIED`,
`LIFT_MISMATCH` (quarantine) and `LIFT_REFUSED` now come after admission. The previous and corrected order is in
c10-lift-admission.

Follow-up items, not changed here (historical behaviour pinned in [c1](c1-characterization.md)):

1. A row lock that is not granted in time answers 500 `UNKNOWN` rather than 503 `UNAVAILABLE`.
2. A resume request on a finished operation answers 404 `NOT_FOUND`.
3. A 21-digit amount answers `INVALID_AMOUNT`, not `AMOUNT_OUT_OF_RANGE`.
4. In the sandbox Compose file, Wallet and Ledger accept the same Transactions credential.

## 3. Gates on the final commit

The results of `sh scripts/check-local.sh` and `sh scripts/check-images.sh` on the exact final commit are reported with
the hand-over. Recording them here would change that commit.

## Final independent reviews

- Money semantics (shared money, hashing, derived ids, unit of work, receipts, outbox, cross-service contracts):
  no regression found.
- Security and recovery (the deployable set as a whole): no critical, high or medium finding; hardening item (a rule
  against unadmitted writes) added in `584c455`.
- Architecture: no critical or high finding; the input-port entity, the database access open to integration and
  messaging, and the outbox mapping in persistence adapters are fixed in `584c455`; the rest are the deviations above.
- Re-review of `584c455`: no defect; the `UnitOfWork.call` gap and the lift items are listed above.

## 4. Owner decisions of 2026-12-15

Approved: `domain.service.policies` (D008-8), `integration.guard` (D008-9) and `WalletCommandService.captureAmounts`
(D008-10); see [spec 008](../spec.md) and the [standard](../../../docs/engineering/modular-service-architecture.md). The
recovery items deferred in section 2 are acknowledged but not accepted as permanent limitations; their follow-up scope is
[spec 009](../../009-recovery-admission-hardening/scope.md) and nothing of it is part of PR #9.

