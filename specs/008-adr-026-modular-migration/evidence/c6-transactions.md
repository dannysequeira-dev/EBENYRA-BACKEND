# C6 Transactions (S25) migration evidence

Structural change only. Transactions is `modular` in the registry. `MAY_BE_LEGACY` is now empty.

## Modules

| Path | artifactId | Parent |
|---|---|---|
| `services/transactions` | `ebenyra-transactions-service` (aggregator) | root |
| `services/transactions/transactions-domain` | `ebenyra-transactions-domain` (aggregator) | root |
| `.../transactions-domain/transactions-domain-core` | `ebenyra-transactions-domain-core` | `build/pure-parent` |
| `.../transactions-domain/transactions-domain-service` | `ebenyra-transactions-domain-service` | `build/pure-parent` |
| `services/transactions/transactions-application` | `ebenyra-transactions-application` | root |
| `services/transactions/transactions-dataaccess` | `ebenyra-transactions-dataaccess` | root |
| `services/transactions/transactions-integration` | `ebenyra-transactions-integration` | root |
| `services/transactions/transactions-container` | `ebenyra-transactions` (only executable) | `services/parent` |

There is no messaging module: the only publication is the outbox row, in `dataaccess.outbox`. Only `domain-service`
declares `common-recovery-trust` (exception E1).

## Class mapping

All names are below `com.ebenyra.transactions`.

| Old | New |
|---|---|
| `TransactionsApplication` | `container.TransactionsApplication` |
| `config.{TransactionsConfiguration, DownstreamProperties, MoneyLimits, RecoveryProperties, ReservationProperties}` | `container.configuration` |
| `domain.{MoneyOperation, Postings, OperationUnderResolution, Quarantine, QuarantineLift, Reservation, ResumeRequest, Escalation}` | `domain.core.entities` |
| `domain.OperationEvent` | `domain.core.events` |
| `domain.{SagaPlan, OperationIdentity, AmountBounds}` | `domain.core.policies` |
| `domain.UnfinishedClassifier` | `domain.core.services` |
| every other `domain` type | `domain.core.valueobjects` |
| `application.{SagaEngine, UnfinishedOperationResolver}` | `domain.service.saga` |
| `application.{MoneyService, QuarantineLiftService, QuarantineService, ReassertionService, RecoveryService, ReservationExpiryService, SagaRecoveryService}` (classes) | interfaces in `domain.service.ports.input.service`, classes `...Impl` in `domain.service.services` |
| `application.{RecoveryIncidents, RecoveryStatements}` | `domain.service.services` |
| `application.MoneyPermissions` | `domain.service.dto` |
| `application.{OperationView, WalletObligations}` | `domain.service.dto.response` |
| `application.port.{IncidentLock, IntentDecisions, MoneyOperations, Quarantines, QuarantineLifts, Reservations, RestoreRecords, ResumeRequests}` | `domain.service.ports.dataaccess` |
| `application.port.{MoneyMetrics, OperationEvents, OwnerReceipts, ProtectionGuard, RecoveryControlEvidence, SagaSteps}` | `domain.service.ports.output` |
| `adapter.in.web.*Controller` | `application.rest.controllers` |
| `adapter.in.scheduling.{RecoveryWorker, ReservationExpiryWorker}` | `application.scheduling` |
| `adapter.in.metrics.BacklogGauges` | `application.metrics` (exception E2) |
| `adapter.out.persistence.{JdbcMoneyOperations, JdbcResumeRequests, JdbcIntentDecisions}` | `dataaccess.operation.adapters` |
| `adapter.out.persistence.JdbcReservations` | `dataaccess.reservation.adapters` |
| `adapter.out.persistence.{JdbcQuarantines, JdbcQuarantineLifts}` | `dataaccess.quarantine.adapters` |
| `adapter.out.persistence.{JdbcRestoreRecords, JdbcIncidentLock}` | `dataaccess.restore.adapters` |
| `adapter.out.outbox.OutboxOperationEvents` | `dataaccess.outbox` |
| `adapter.out.http.*` | `integration.http` |
| `adapter.out.guard.UnavailableProtectionGuard` | `integration.guard` |
| `adapter.out.metrics.MicrometerMoneyMetrics` | `integration.metrics` |

`SagaRecoveryService` and `SagaRecoveryServiceImpl` have the names that the gate exempts for the ordinary saga retry.

## New types

- Input ports: the seven interfaces above, with the former public methods.
- `domain.service.dto.command`: `ReservationProduct`, `DecisionType`, `QuarantineFinding` (was
  `QuarantineService.Entry`) and `LiftProof`, so that controllers reach no domain or recovery-trust type. Enum constants,
  component names and order equal those they stand for. `QuarantineLiftServiceImpl` converts `LiftProof` to
  `LiftVerifier.Proof` value by value, null to null; `LiftProof` has the same compact constructor.
- `domain.service.dto.response`: `LiftReport`, `QuarantineReport`, `ReassertionReport` (the former nested `Report`
  records), `QuarantineStatus`, `BacklogView`, `PendingOperationView`, `RecordedOperationView`,
  `UnfinishedOperationView`.
- `domain.service.mappers.MoneyViews`.
- `dataaccess.*.entities`: `MoneyOperationRow`, `IntentDecisionRow`, `IntentDenialRow`, `ResumeRequestRow`,
  `ReservationRow`, `QuarantineRow`, `QuarantineLiftRow`, `EscalationRow`, with `OperationRowMapper`,
  `IntentDecisionRowMapper`, `ReservationRowMapper`, `QuarantineRowMapper`, `RestoreRowMapper`.

## Statements on behaviour

SQL text, parameters, conditional writes, row counts, lock order, lease, epoch, watermark and fencing checks,
`UnitOfWork` and admission placement and the `isActualTransactionActive` guards are unchanged. The two ADR-018
multi-aggregate transactions (`MoneyService.submit`, now in `MoneyServiceImpl`, and `SagaEngine.finish`) have the same
scope: `SagaEngine` changed only its package and imports.

`JdbcIntentDecisions` no longer imports `HttpStatus` or `HttpErrors`. `IntentDecisionRowMapper` holds the same pairs
(400, 403, 404, 409, 503) and fails closed with `IllegalArgumentException` on any other stored status.
`JdbcIntentDecisionsStatusTest` keeps every assertion.

Transactions stores no receipt, saga or other JSON document from a response DTO. The outbox payload is a map that the
adapter builds, unchanged.

## Deviations and observable differences

- `UnfinishedOperationResolver.REASON_PREFIX` is `public` (was package-private), because its readers are now in another
  package.
- `OperationView` has a method `outcomePending()`, so that the controller reads no domain enum. It is not a record
  component and is not serialized.
- The input port `MoneyService` keeps `expire(Scope, Reservation)`, which takes a domain entity. Only the expiry use case
  calls it; the gate accepts it. A reviewer may prefer a separate contract.
- Logger names follow the new class and package names (ECS field `log.logger`). The Spring `tasks.scheduled.execution`
  observation also tags the class name of each worker. No dashboard, alert or configuration in the repository names
  either.
- `ReserveRequest.product` and the quarantine `category` are read into the DTO enums. A value that is not a constant is
  still refused as a malformed request.
- Read projections that have no write (`Backlog`, `PendingOperation`, `RecordedOperation`, `UnfinishedOperation`,
  `OperationUnderResolution`, `RecordedStep`, `Reservations.Expired`) are still mapped directly from the result set,
  without a `Row` type.
- The unreachable exception for an unknown stored status in `JdbcIntentDecisions` has another message text.

## Beans

Names are unchanged and there is no new bean. The wiring moved from component scanning to `@Bean` methods of
`TransactionsConfiguration`. The conditional of the two workers moved to their `@Bean` methods.
`unavailableProtectionGuard` remains the wired default. These adapters and workers lost `@Component`;
`@Repository` and `@RestController` stay.

The only golden change is `goldens/beans/transactions.json`, edited by simple type name: `moneyService`,
`quarantineLiftService`, `quarantineService`, `reassertionService`, `recoveryService`, `reservationExpiryService` and
`sagaRecoveryService` now have the type `...Impl`.

## Files and resources

| Old | New |
|---|---|
| `services/transactions/src/main/resources/db/transactions/V*.sql` (13 files) | `services/transactions/transactions-container/src/main/resources/db/transactions/` (byte-identical) |
| `services/transactions/src/main/resources/transactions.yml` | `services/transactions/transactions-container/src/main/resources/transactions.yml` (byte-identical) |
| jar `services/transactions/target/ebenyra-transactions-0.1.0-SNAPSHOT-exec.jar` | `services/transactions/transactions-container/target/` (same name) |

Also changed: root `pom.xml` (dependency management), `services/transactions/Dockerfile`,
`config/spotbugs-exclude.xml` (new names, exact types), `docs/architecture/service-profiles.json`, the imports of seven
files in `tests/financial-e2e`.

## Gate

`MAY_BE_LEGACY` is empty. `Registry` has an overload that takes the allowlist, so that `RegistryTest` still proves the
legacy rules with a synthetic one, and one case was added: no migrated service may return to the legacy layout. No rule
of `ModularRules`, `ModuleGraph`, `ArchitectureRules` or `BuildGuards` changed.

## Test relocation

| Old (below `services/transactions/src/test/java/com/ebenyra/transactions`) | New |
|---|---|
| `domain/{MoneyOperationTest, QuarantineTest}` | `domain-core`, `domain/core/entities` |
| `domain/OperationIdentityTest` | `domain-core`, `domain/core/policies` |
| `domain/UnfinishedClassifierTest` | `domain-core`, `domain/core/services` |
| `application/{LiftProofFixture, MoneyServiceGuardTest, QuarantineLiftServiceTest, QuarantineServiceTest, ReassertionServiceTest}` | `domain-service`, `domain/service/services` |
| `application/UnfinishedOperationResolverTest` | `domain-service`, `domain/service/saga` |
| `adapter/out/persistence/JdbcIntentDecisionsStatusTest` | `dataaccess`, `dataaccess/operation/adapters` |
| `adapter/out/http/{HttpSagaStepsTest, HttpRecoveryEvidenceTest}` | `integration`, `integration/http` |

The only changes are packages, imports and the names of the constructed and returned types. Assertions are identical,
and the count of `@Test` and `@ParameterizedTest` annotations is 96 before and after.

## Local note

The aggregator keeps the path of the former module. A `services/transactions/target` left by an earlier build makes
SpotBugs judge the old classes; delete it once after checking out this change.

## Results

Run on the working tree on top of `a25fda2`, not committed.

| Check | Result |
|---|---|
| `sh scripts/format.sh` | exit 0 |
| `docker compose run --rm test` (full run with integration tests) | BUILD SUCCESS, 22:09 min; 0 failures, 0 errors, 0 skipped, including 343 architecture tests, transactions unit tests 112 (domain-core 32, domain-service 52, dataaccess 19, integration 9) and 400 in `tests/financial-e2e` |
| `docker build -f services/transactions/Dockerfile .` | exit 0 |
| Markdown lint (Compose `lint` service) | 185 files, 0 issues |

The HTTP, persisted, meter, bean and Flyway pins passed with no golden change other than the bean type names above.

Not run: `sh scripts/check-local.sh`, `sh scripts/check-images.sh` and the independent security and risk review (T6.6).

## Gates and independent review

- Commit `917658d`: local gate exit 0 (architecture 343 tests, financial E2E 400, no failures or skips); image gate
  exit 0 (smoke, coordinated disaster-recovery drill, per-database restore, SIGTERM drain, scans and SBOMs).
- Independent security, financial-integrity and recovery review against `f8f54e0`: no findings.
- Independent money-correctness and saga-semantics review: no findings.
- Review notes: the data-access module keeps its own error-kind to HTTP status table (pinned by the status test);
  `MoneyService.expire` takes a domain entity on the input port.

