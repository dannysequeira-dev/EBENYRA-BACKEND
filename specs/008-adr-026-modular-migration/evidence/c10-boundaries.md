# C10 (T10.3, T10.4, T10.5): receipt representation, DTO boundaries, semantic packages

Base: `4172b91` plus the uncommitted amendment. No database change: no migration, SQL statement or schema is touched.
JSON values, names and order, accepted inputs, invalid-input handling, amount parsing, error precedence, permission
strings and authorization behaviour are the same. The goldens (HTTP, persisted, meters) are unchanged; the one golden
edit is a hand edit of the bean inventory (section 4).

## 1. T10.3 Wallet receipt representation

| Before | After |
|---|---|
| `domain.service.dto.receipt.ReceiptDocument` (domain-service), the type of `IdempotentCommands.execute` in `WalletCommandServiceImpl` | `dataaccess.wallet.entities.ReceiptDocument` (wallet-dataaccess): same record, same components, order and `Status` names |
| `CommandResults.document(CommandResult)` and `CommandResults.response(ReceiptDocument)` in domain-service | `dataaccess.wallet.mappers.ReceiptDocumentMapper.document` and `.response`, the same bodies |
| the use case called the shared `IdempotentCommands` | the use case calls the new port `domain.service.ports.dataaccess.RecordedCommands`; `dataaccess.wallet.adapters.ReceiptRecordedCommands` wraps the shared `IdempotentCommands` and maps `CommandResult` to and from the document |

The port is transport-neutral: `CommandResult execute(Scope, String commandKey, String hash, Supplier<CommandResult>
effect)`, "must be called inside a transaction". `domain-service` no longer imports `IdempotentCommands`, and nothing in
it depends on dataaccess.

Preserved, and how:

- Receipt JSON: the stored value is still `json.writeValueAsString(ReceiptDocument)`; the record is the same, so the field
  names, their order (`status`, `reason`, `walletId`, `movementId`, `available`, `held`, `currency`, `walletVersion`) and
  the status names are the same. `JdbcStoredReceipts` reads the same type from its new package, so receipts already
  written deserialize as before. `ReceiptDocumentMapperTest` (new, 3 tests) pins the serialized form, a historical
  denied receipt and every status; the persisted golden `money-flows.json` is unchanged and passes.
- Idempotency: `CommandReceipts` is not touched (same-hash replay, different-hash conflict, the insert before the effect,
  the transaction requirement). The order inside one command is the same: claim, then `commands.execute`, inside it
  `identify` and then the effect and the deferral of a denied reassertion.
- Wiring: the container builds `ReceiptRecordedCommands` over the existing `idempotentCommands` bean.

## 2. T10.4 DTO boundaries

Application contracts no longer expose service-owned core types. The shared primitives (`Money`, `CurrencyUnit`, `Scope`,
`Problem`) stay.

### Ledger

| Core type in a contract | Contract type | Mapping |
|---|---|---|
| `Account`, `Side` in `PostingLine` (command) | `dto.command.PostingAccount`, `PostingSide` | `JournalViews.instructions` (same absent-list, absent-line and absent-value handling) |
| `Account`, `Side` in `JournalView.Line` (response) | `dto.response.JournalAccount`, `JournalSide` | `JournalViews.of(Journal)` |

### Transactions

| Core type in a contract | Contract type |
|---|---|
| `OperationType` in `OperationView`, `RecordedOperationView`, `UnfinishedOperationView` | `dto.response.OperationTypeView` |
| `OperationStatus` in `OperationView`, `RecordedOperationView` | `dto.response.OperationStatusView` |
| `ReservationState` in `OperationView` | `dto.response.ReservationStateView` |
| `Step` in `RecordedOperationView`, `UnfinishedOperationView` | `dto.response.StepView` |

The mapping is `MoneyViews` (the operation view moved there from `MoneyServiceImpl.view`, with the same reason rule:
a reason only for `REJECTED`). `DecisionType`, `ReservationProduct` and `QuarantineFinding.Category` were already DTO enums
with the names of the domain; `QuarantineReport` and `QuarantineStatus` carry no core type.

### Wallet

`CaptureAmounts` is now a plain record of three `Money`. Its constructor used to build a `CaptureTerms` so that bad amounts
were refused where the controller builds the command, before `reassertion(mode)` and anything else evaluated after it.
That order is kept without the core type: the input port has a new `WalletCommandService.captureAmounts(Money, Money,
Money)` that states the amounts through `CaptureTerms` (the rule stays in the core, not copied) and returns the record;
the controller calls it at the same place of the argument list. `capture` still builds the terms. A clean way existed,
so there is no exception to report. `WalletCommandServiceCaptureAmountsTest` (new, 3 tests) pins the refusals (code
`INVALID_AMOUNT`, the two messages and their precedence).

### Request deserialization

The new request enums have exactly the constant names of the core ones, and the platform maps every unreadable body
(unknown or invalid enum constant, wrong type) to the same generic `INVALID_REQUEST` answer, so no part of the error
body depends on an enum class name. Null stays null and is mapped to null (the journal and the use cases refuse it where
they did). `JournalViewsTest` and `MoneyViewsTest` (new, 3 tests each) state that every pair of enums has the same
constant names in the same order, and the ledger and transactions HTTP goldens pass unchanged.

### Gate

New rule `ModularRules.applicationContractsHideTheCore`: no class in `domain.service.dto..`, `domain.service.ports.input..`,
`domain.service.policies..` or `application..` depends on `domain.core..`. It is in `ModularRules.all`, so the registry
runs it for Wallet, Ledger and Transactions. Violating fixture `violations/dtocore` (a DTO command, a DTO view with a core
type in a generic, an input port, a permission-name class and a controller; all five reported). The compliant fixture
passes it and the production services pass it. It selects classes in every service (the DTO package is never empty), so
it is not vacuous. No exception exists: the rule has no list.

## 3. T10.5 Semantic packages and permission names

### Placement rule

`classesSitInSemanticPackages` now matches the packages of the standard exactly (`ModularRules.semanticPackages`), so a
package below one of them or beside them is no semantic package:

| Module | Before | Now |
|---|---|---|
| domain-service ports | any `ports..` | `ports.input.service`, `ports.input.message`, `ports.output`, `ports.output.message`, `ports.dataaccess` |
| domain-service dto | any `dto..` | `dto.command`, `dto.query`, `dto.response`, `dto.message` |
| domain-service others | `handlers..`, `services..`, `mappers..`, `saga..`, `outbox..` | `handlers.command`, `handlers.query`, `handlers.message`; `services`, `mappers`, `saga`, `outbox` exactly; `policies` added (below) |
| application | `rest..`, `websocket..`, `scheduling..`, `metrics..`, `exceptions..` | `rest.controllers`, `websocket`, `scheduling`, `exceptions.handlers`, and `metrics` (spec 008, E2, with its own rule) |
| dataaccess | `*.entities..` and so on, `outbox..`, `inbox..` | `<aggregate>.{entities,repositories,mappers,adapters}`, `outbox`, `inbox`, exactly |
| integration | any `integration.*..` | `http`, `grpc`, `crypto`, `clocks`, `metrics`, `guard` |
| messaging | `messages..`, `mappers..` and so on | `listeners`, `publishers`, `mappers`, `messages.inbound`, `messages.outbound`, `outbox.relay` |

Fixtures: the compliant service now has classes in `handlers.command` (moved from `handlers`), `integration.http` (moved
from `integration.notify`), `application.exceptions.handlers` (new) and `domain.service.policies` (new, used by the
controller); the placement violations gained 12 classes (the `dto` root, `dto.receipt`, the `handlers` root, the
`ports.input` root, a package below `ports.dataaccess`, `application.exceptions`, the `application.rest` root, a package
below `rest.controllers`, a package below `entities`, one below `dataaccess.outbox`, an unnamed integration kind, the
`messaging.messages` root), all reported by name. `theSemanticPackagesAreThoseOfTheStandardAndNoBroaderOnes` states the exact
list. No production class moved because of the placement alone, except the three below.

Placement of existing classes: `WalletPermissions` and `MoneyPermissions` left `dto` for `policies`; `ReceiptDocument`
left `dto.receipt` for dataaccess. `integration.guard` is a populated package, named in the list for the stand-in
`UnavailableProtectionGuard` (it implements the `ProtectionGuard` port and refuses; it is not an HTTP client).

### Permission names

Decision from the standard: the names are needed by the inbound controllers (they authorize before any other work, so
the order of refusals does not change), the use cases (`Actor.require`) and the container (credential rules). The
matrix lets the application see only input ports and DTOs, and forbids it the core; a shared library may not hold a
service permission. No existing package was reachable by all three without breaking the matrix, so the standard gets one
package, `domain.service.policies` ("permission names shared by inbound code and use cases; no core dependency",
mirroring the core `policies`). This is an addition to the standard text in
`docs/engineering/modular-service-architecture.md` and is a decision for the owner to confirm.

| Service | Class | Strings |
|---|---|---|
| Wallet | `WalletPermissions` (moved) | unchanged |
| Transactions | `MoneyPermissions` (moved; `reserve(Product)` is now `reserve(Enum<?>)`, the same `money:reserve:<NAME>`) | unchanged |
| Ledger | `LedgerPermissions` (new): `ledger:post`, `ledger:read`, `ledger:receipt:read` | the literals of `LedgerController`, identical |

`applicationUsesOnlyInputPortsAndDtos` lets the application see `policies`; the new rule keeps `policies` free of the core.
The controllers and use cases require the same permission at the same point as before.

## 4. Goldens touched

Only `tests/financial-e2e/src/test/resources/goldens/beans/wallet.json`, by hand: one entry added,
`"receiptRecordedCommands" : "ReceiptRecordedCommands"`, for the new adapter bean. Every existing entry (including
`idempotentCommands : CommandReceipts` and `jdbcStoredReceipts`) is unchanged. No other golden was edited; write mode was
never used. The bean, HTTP, persisted and meter goldens all pass.

## 5. Results

| Check | Result |
|---|---|
| `sh scripts/format.sh` | applied; the build's format check passes |
| `docker compose run --rm test` (one container, then `docker compose down`) | BUILD SUCCESS: 36 modules; architecture module 361 tests (ModularRuleDetectionTest 57, ProductionArchitectureTest 157, RuleDetectionTest 65, ModuleGraphTest 55, RegistryTest 20, BuildGuardsTest 5, FlywayHistoryTest 2), financial-e2e 404 integration tests; the unit and integration tests of all modules sum to 1530 executed, none failed or skipped. The new tests ran: `ReceiptDocumentMapperTest`, `WalletCommandServiceCaptureAmountsTest`, `JournalViewsTest`, `MoneyViewsTest` (3 each) |
| Markdown lint (`docker compose run --rm lint`) | 0 issues in 191 files |

## 6. Not done, and why

- `sh scripts/check-local.sh` and `sh scripts/check-images.sh`, the DR and restore drills and the clean-repository build are
  T10.9 on the exact final commit.
- Nothing was committed or pushed.
- Owner decisions (approved 2026-12-15, spec 008 D008-8 to D008-10): (a) the `domain.service.policies` package in the
  standard; (b) `integration.guard` in the list of integration packages; (c) the input-port method `captureAmounts`,
  instead of duplicating the capture rule in the DTO.
