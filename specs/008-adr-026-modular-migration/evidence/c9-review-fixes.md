# C9: final-review fixes

Base: `b91d760`. Structural only. No HTTP, SQL, money, wire or event contract change. No golden file was edited or
rewritten.

## 1. No entity on an input port (Transactions)

`MoneyService.expire(Scope, Reservation)` left the input port. The expiry use case now depends on
`domain.service.services.ExpiryCancellation`, which `MoneyServiceImpl` implements. The method body, its transaction,
locking, hashing and admission mode are unchanged. In the container, the `moneyService` bean method now returns
`MoneyServiceImpl` so that the second contract can be injected; bean names are unchanged.

New rule `inputServicePortsExposeNoEntity`: no method of a type in `domain.service.ports.input.service` involves a
`domain.core.entities` type in its parameters, return type or their generics. A search of the three modular services
found `MoneyService.expire` as the only violation.

## 2. Adapter matrix

- New rule `adaptersBeyondDataaccessUseNoDatabase`: classes in `..integration..` and `..messaging..` do not depend on
  `java.sql`, `javax.sql`, `org.springframework.jdbc`, Jakarta Persistence, Hibernate, Flyway or `org.postgresql`. It
  judges class dependencies, not the jars on the classpath.
- `outboundAdaptersSeeOnlyContracts` now refuses `domain.service.ports.input` to every outbound adapter except
  `messaging.listeners` and `messaging.outbox.relay`.

No service has a messaging module today; for messaging these rules are shown by fixtures only.

## 3. Outbox event mapping in the use case

| Service | DTO (`domain.service.dto.message`) | Mapper (`domain.service.mappers`) | Output port |
|---|---|---|---|
| Wallet | `WalletMessage` | `WalletMessages` | `WalletEventPublisher.publish(Scope, WalletMessage)` |
| Ledger | `JournalMessage` | `JournalMessages` | `JournalEventPublisher.publish(Scope, JournalMessage)` |
| Transactions | `OperationMessage` | `OperationMessages` | `OperationEvents.publish(Scope, OperationMessage)` |

Each DTO holds the event type, aggregate id, aggregate version and payload. The adapter adds the aggregate type and
appends the envelope. Every publish call stays at the same place in the same transaction. The twelve event types all
occur in `goldens/persisted`.

## 4. Fenced services write only under admission

New rule `fencedServicesWriteOnlyAdmitted`, applied to every service that depends on `FenceConfiguration`. The gate
asserts that these are exactly Ledger, Reconciliation, Transactions and Wallet. It refuses calls and method references
to `UnitOfWork.required` and `UnitOfWork.run`.

**Open gap, owner decision needed.** `UnitOfWork.call` is also a shorthand for `required` and is **not** refused.
`QuarantineLiftServiceImpl.lift` (Transactions) calls `transaction.call(() -> record(...))`: the outer transaction
opens without admission, reads, and its only write joins it through `admittedCall(AdmissionMode.LIFT, ...)`. Refusing
`call` needs that use case to admit as the first action of the outer transaction, which moves the admission check
ahead of the lift validations and so changes which refusal a fenced or invalid request receives. That is a behaviour
change, so it was not made here, and no exclusion was added to the gate.

## Fixtures

Violating, under `archfixtures/modular/violations`: `portentity`, `adapterdatabase`, `drivingadapter`, `unadmitted`.
Compliant: the existing compliant service (input port, integration notifier, listener and relay) plus
`domain/service/handlers/AdmittedCountingHandler`. The database and input-port rules also fail on an empty selection
when the module is declared present.

## Verification

- `sh scripts/format.sh`, then `docker compose run --rm test`: `BUILD SUCCESS` in 21:26. No module reports a failure,
  error or skipped test; the module summaries add up to 1499 tests.
- Architecture module: 356 tests, of which `ProductionArchitectureTest` 154 and `ModularRuleDetectionTest` 55.
- `HttpContractCharacterizationIT`, `PersistedContractCharacterizationIT` and `ServiceInventoryCharacterizationIT`
  pass against the committed goldens. No golden file changed.
- `docker compose down` run afterwards. Nothing committed or pushed.

Two earlier runs failed and led to these changes:

- SpotBugs (`EI_EXPOSE_REP`, `EI_EXPOSE_REP2`) refused the mutable payload map of `WalletMessage`. All three message
  records now keep `Map.copyOf(payload)`.
- `JournalCommandServiceTest` implements the changed port with a lambda and did not compile. It and
  `UnfinishedOperationResolverTest` now use the message types. The resolver test states the expected event type,
  version and payload as literals; no assertion was removed.
