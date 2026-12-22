# C2 shared modules evidence

Checkpoint commit `3fc7610`. `libs/money` and `libs/platform` are removed; their types moved with
history. Old packages are `com.ebenyra.money` (`libs/money`), and `com.ebenyra.platform` and
`com.ebenyra.platform.core` (`libs/platform`).

## Old types to new modules

| Old location | Types | New module (package) |
|---|---|---|
| `libs/money` | Money, CurrencyUnit, MoneyException | `common/java/common-domain` (`common.domain.money`) |
| `platform.core` | Problem, ErrorKind | `common-domain` (`common.domain.exceptions`) |
| `platform.core` | Scope | `common-domain` (`common.domain.valueobjects`) |
| `platform.core` | Digests, DerivedId, RequestHash | `common-domain` (`common.domain.identity`) |
| `platform.core` | Actor, AdmissionGate, AdmissionMode, IdempotentCommands, OutboxWriter, UnitOfWork | `common/java/common-application` (`common.application.ports`) |
| `platform.core` | ApprovalWindow, CanonicalStatement, FenceTimeouts, LeaseStatement, LiftStatements, LiftVerifier, RecoveryApproval, RecoveryTrust, ReopeningVerifier, SignedStatements, StatementTimes | `common/java/common-recovery-trust` (`common.recoverytrust`) |
| `platform` | ApiError, ApiExceptionHandler, Caller, CallerPolicy, CorrelationFilter, HttpErrors, PlatformAutoConfiguration, ServiceAuthFilter, ServiceAuthProperties, StrictJsonCustomizer, TransportPolicy, TransportProperties | `infrastructure/platform/java` (`infrastructure.platform`) |
| `platform` | CommandReceipts, SpringUnitOfWork | `infrastructure/dataaccess/java` (`infrastructure.dataaccess`) |
| `platform` | Outbox | `infrastructure/outbox/java` (`infrastructure.outbox`) |
| `platform` | FenceConfiguration, FenceCoordinator, FenceMetrics, FenceMonitor, FenceProperties, GateDatabase, GateDatabaseProperties, HttpFenceLeaseClient, JdbcAdmissionGate, JdbcGateView, RecoveryEpochHeaderFilter | `infrastructure/recovery-admission/java` (`infrastructure.recoveryadmission`) |
| `platform.core` | FenceLease, GateView, LeaseSource | `infrastructure/recovery-admission/java` (`infrastructure.recoveryadmission`) |

Tests moved with their types (`MoneyTest`, `FingerprintVectorTest`, the recovery trust tests and
`OpeningFixture`, the fence tests and `ServiceAuthFilterTest`).

## Bean inventory change

The single platform auto-configuration was split, which added the configuration beans
`DataaccessAutoConfiguration` and `OutboxAutoConfiguration`.

## Gates

As reported by the owner's session that ran them, not re-run by the C3 work: the local gate passed
(all green, including 400 end-to-end tests) and the image gate passed.

## Commit gate, image gate and security review

- The commit passed the local gate (exit 0; architecture 139 tests, financial E2E 400) and the image gate (exit 0).
- Independent security review: no regression. Two findings, both pre-existing gaps closed at C3: the recovery-trust
  module was not restricted against key custody or file access, and its test fixtures were unrestricted.
