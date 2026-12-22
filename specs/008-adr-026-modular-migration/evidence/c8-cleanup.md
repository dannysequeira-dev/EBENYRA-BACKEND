# C8: cleanup

Base: `ce5a86b`. Test gate, registry metadata and documentation only. No production source, POM, Dockerfile, Compose or
script changed.

## T8.1 Legacy allowance removed

| Removed | Replaced by |
|---|---|
| `legacy-rich-allowed` layout state, `MAY_BE_LEGACY`, the `violations(Set)` overload | The only layout states are `modular` and `profile-native`; the old value is now an unknown `layout_state` |
| "A Rich service is either legacy or modular" | A materialized Rich service must be `modular` |
| `state_at_audit` in the registry reader | Nothing; only the legacy rules read it |
| `com.ebenyra.transactions.application.SagaRecoveryService` in `ORDINARY_SAGA_RETRY` | Nothing; the class no longer exists. The input port and its `Impl` remain |

No rule of `ArchitectureRules` existed only for the package-only Rich layout. Every package rule also judges
Reconciliation and Recovery Control (`profile-native`), and `adapter.out.persistence` and `config` also bound where an
ORM-first moderate service may use ORM. No rule was removed or narrowed; their fixtures in `RuleDetectionTest` are
unchanged apart from the list of the retry exemption.

The `Impl` entry of the retry exemption is not needed by any scheduled class today (`RecoveryWorker` depends on the
port). It names an existing class and spec 008, D008-6 covers it, so it was kept.

### Reclassification and relabelling

Before C8 nothing pinned the profile assignments: only the ORM-first set of ADR-027 was pinned. `RegistryTest` now pins
the profile of all 35 services and 3 technical deployables by id and name (ADR-018, ADR-020).

| New test | Shows |
|---|---|
| `theProfileAssignmentsAreThoseOfAdr018AndAdr020` | The registry states exactly the approved assignments |
| `aReclassifiedOrRelabelledServiceIsNoticed` | Violating fixture: a reclassified Wallet and a renamed Ledger match no approved assignment |
| `noRichServiceMayUseAPackageLayout` | Violating fixtures for Wallet, Ledger, Transactions and Cashier; the compliant one is `aSoundRegistryIsAccepted` |
| `everyMaterializedRichServiceOfTheRepositoryIsModular` | The materialized Rich services are Wallet, Ledger and Transactions, all modular |
| `theSagaRetryExemptionIsWhatAdmitsTheRecoveryWorker` | With no exemption the rule refuses the real `RecoveryWorker` and nothing else in Transactions, so it is not vacuous |
| `everyProductionTypeThatARuleNamesExists` | Technical ports, admission types, shared mechanisms and the retry exemption all name classes in production |

A search of the tracked files outside `docs/`, `specs/` and the architecture fixtures for `com.ebenyra` class names
without a source file found only the removed legacy name.

### Test count

Architecture tests: **343 before** (measured on `ce5a86b`), **342 after**, no failure or skip.

| Class | Before | After | Reason |
|---|---|---|---|
| `RegistryTest` | 23 | 20 | See below |
| `ProductionArchitectureTest` | 142 | 144 | The two new tests above |
| `RuleDetectionTest`, `ModularRuleDetectionTest`, `ModuleGraphTest`, `BuildGuardsTest`, `FlywayHistoryTest` | 65, 51, 55, 5, 2 | same | unchanged |

`RegistryTest` relocation:

- `anInconsistentServiceIsNamed` went from 14 cases to 8. Removed, because they tested only the allowance: Wallet,
  Ledger and Pricing Engine outside the allowlist, a legacy service that did not exist at the audit, a non-Rich legacy
  service, and a modular service still on the allowlist. The cases for a wrong single module and a missing module list
  now use a moderate service, the unknown layout state case is unchanged, and "is a Rich service" now expects "must be
  modular".
- `noServiceMayReturnToTheLegacyLayout` is now `noRichServiceMayUseAPackageLayout`.
- `aSoundRegistryIsAccepted` and `aWrongSchemaADuplicateAndAMisplacedSharedModuleAreNamed` use a moderate service where
  they used a legacy one.
- Three methods are new: the first, second and fourth of the table above.

## T8.2 Registry, parent content and Graphify

- Registry: removed `state_at_audit` (38 entries), `layout` (38 entries) and `audited_base`. No code, script or
  configuration read `layout` or `audited_base`. `layout` was not checked by anything: `layout_state` states the layout of
  a materialized service and the profile determines the target of any other. `schema_version` stays 3; the gate is the
  only reader and changed with it. The one sentence of the migration handoff that cited `state_at_audit` was updated.
- Parent content: nothing removed. `services/parent` serves the moderate services and the Rich containers (C7), and no
  POM or Dockerfile refers to `libs/`.
- `docs/engineering/architecture-testing.md` and the scope paragraph of `knowledge-graph.md` (it still named `libs/`)
  now describe the current state. Remaining documentation is C9, including the legacy wording in
  `hexagonal-architecture.md` and in the `architecture-testing` and `service-architecture-migration` skills.

### Graphify

`status` reported STALE (commit, branch, worktree, extraction scope); `rebuild` exit 0; `status` then FRESH.
8,164 nodes. All 472 tracked main Java files are in the graph (`services/`, `common/`, `infrastructure/`), no node names
a missing file or `libs/`, and `git ls-files graphify-out` is empty. `.graphifyignore` needed no change.

| Query | Result checked against source |
|---|---|
| `affected UnitOfWork --depth 1` | All 32 production files that name `UnitOfWork` (port file excluded) are listed |
| Ledger posting path | `LedgerController` references `JournalCommandService`; `JournalCommandServiceImpl` implements it and references `JournalRepository`; `JdbcJournalRepository` implements that. Matches source. The broad `query` form was truncated (34 of 606 nodes) |
| `path` `MoneyController` to `SagaEngine` | No directed path. Undirected: a 2-hop path through the imports of `TransactionsConfiguration`, which is wiring, not the call chain |
| Same chain hop by hop | `MoneyController` to `MoneyService`, `MoneyServiceImpl` implements it, `MoneyServiceImpl` to `SagaEngine`: each confirmed (`MoneyServiceImpl` calls `engine.drive`) |

Limit: the graph does not follow an interface to its implementation in a directed path, so a call chain across an input
port must be asked hop by hop. Short class names are often ambiguous with the node of the wiring method; use the node id.

## Verification

| Command | Result |
|---|---|
| `sh scripts/format.sh` | exit 0 |
| `mvn -DskipITs verify` (fast build, Compose `test` service) | BUILD SUCCESS |
| Markdown lint, `docker compose run --rm --no-deps lint` | 187 files, 0 issues |

Not run at this checkpoint: the integration tests, `sh scripts/check-local.sh` and `sh scripts/check-images.sh`.

## Commit gate

The statement above that the full gate was not run describes the implementation run. The commit `b91d760` passed the
local gate (exit 0; architecture 342 tests, financial E2E 400).
