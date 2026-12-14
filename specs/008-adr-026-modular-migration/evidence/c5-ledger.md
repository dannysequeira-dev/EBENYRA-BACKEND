# C5 Ledger (S28) migration evidence

Structural change only. Ledger is `modular` in the registry and is no longer in `MAY_BE_LEGACY`.

## Modules

| Path | artifactId | Parent |
|---|---|---|
| `services/ledger` | `ebenyra-ledger-service` (aggregator) | root |
| `services/ledger/ledger-domain` | `ebenyra-ledger-domain` (aggregator) | root |
| `.../ledger-domain/ledger-domain-core` | `ebenyra-ledger-domain-core` | `build/pure-parent` |
| `.../ledger-domain/ledger-domain-service` | `ebenyra-ledger-domain-service` | `build/pure-parent` |
| `services/ledger/ledger-application` | `ebenyra-ledger-application` | root |
| `services/ledger/ledger-dataaccess` | `ebenyra-ledger-dataaccess` | root |
| `services/ledger/ledger-container` | `ebenyra-ledger` (only executable) | `services/parent` |

There is no messaging or integration module and no `dataaccess.journal.repositories` package. Ledger stores no receipt
document (the journal is its receipt), so there is no `dto.receipt` record.

## Class mapping

All names are below `com.ebenyra.ledger`.

| Old | New |
|---|---|
| `LedgerApplication` | `container.LedgerApplication` |
| `config.LedgerConfiguration` | `container.configuration.LedgerConfiguration` |
| `domain.{Journal, JournalEntry}` | `domain.core.entities` |
| `domain.{Account, Side, IntentClaim, PostingInstruction, PlayerCashMovement, PlayerCashReference, JournalFact}` | `domain.core.valueobjects` |
| `domain.JournalEvent` | `domain.core.events.JournalEvent` |
| `domain.JournalIdentity` | `domain.core.policies.JournalIdentity` |
| `application.{JournalCommandService, LedgerQueryService}` (classes) | interfaces in `domain.service.ports.input.service`, classes `...Impl` in `domain.service.services` |
| `application.{JournalView, OwnerReceipt, WalletJournal, WalletJournals}` | `domain.service.dto.response` |
| `application.JournalView#of`, `application.WalletJournal#of` | `domain.service.mappers.JournalViews` |
| `application.port.{JournalRepository, PlayerCashPositions}` | `domain.service.ports.dataaccess` |
| `application.port.JournalEventPublisher` | `domain.service.ports.output.JournalEventPublisher` |
| `adapter.in.web.LedgerController` | `application.rest.controllers.LedgerController` |
| `adapter.out.persistence.{JdbcJournalRepository, JdbcPlayerCashPositions}` | `dataaccess.journal.adapters` |
| `adapter.out.outbox.OutboxJournalEventPublisher` | `dataaccess.outbox.OutboxJournalEventPublisher` |

New types, needed because the controller may see only input ports and DTOs:

- `domain.service.dto.command.PostingLine`: the requested line, with the components of `PostingInstruction` in the same
  order and the same `Account` and `Side` enums, so a request body is read as before.
- `domain.service.dto.command.IntentDeclaration`: the intent fingerprint and reservation as sent. The use case builds the
  `IntentClaim`; neither constructor validates, so the order of refusals is unchanged.
- `domain.service.dto.response.{JournalFactView, PlayerCashReferenceView}`: the response forms of `JournalFact` and
  `PlayerCashReference`, with the same components in the same order.
- `dataaccess.journal.entities.{JournalRow, JournalLineRow, JournalFactRow, PlayerCashMovementRow,
  PlayerCashReferenceRow}` and `dataaccess.journal.mappers.JournalRowMapper`.

SQL text, the `ON CONFLICT DO NOTHING` insert that arbitrates every uniqueness guarantee, the append-only write set,
the reversal rules and the `UnitOfWork` boundaries are unchanged. Row values are now read into a `Row` and mapped, and
writes bind the fields of a `Row`. The currency of a stored journal is still parsed before its lines are read. The
outbox event types, aggregate version and payload are unchanged.

## Beans

Names are unchanged. The wiring moved from component scanning to `@Bean` methods of `LedgerConfiguration`.

| Bean name | Old simple type | New simple type |
|---|---|---|
| `journalCommandService` | `JournalCommandService` | `JournalCommandServiceImpl` |
| `ledgerQueryService` | `LedgerQueryService` | `LedgerQueryServiceImpl` |

`ledgerController`, `jdbcJournalRepository`, `jdbcPlayerCashPositions`, `outboxJournalEventPublisher`,
`recoveryEpochFilter` and `ledgerConfiguration` keep name and type. `OutboxJournalEventPublisher` lost `@Component`,
which only served scanning. `@Repository` and `@RestController` stay. The two rows above are the only golden change
(`goldens/beans/ledger.json`, edited by hand).

## Files and resources

| Old | New |
|---|---|
| `services/ledger/src/main/resources/db/ledger/V*.sql` (6 files) | `services/ledger/ledger-container/src/main/resources/db/ledger/` (byte-identical, checked against `flyway-sha256.txt`) |
| `services/ledger/src/main/resources/ledger.yml` | `services/ledger/ledger-container/src/main/resources/ledger.yml` |
| jar `services/ledger/target/ebenyra-ledger-0.1.0-SNAPSHOT-exec.jar` | `services/ledger/ledger-container/target/` (same name) |

## Test relocation

| Old (below `services/ledger/src/test/java/com/ebenyra/ledger`) | New |
|---|---|
| `domain/JournalTest.java` | `ledger-domain/ledger-domain-core/src/test/java/com/ebenyra/ledger/domain/core/entities/JournalTest.java` |
| `application/JournalCommandServiceTest.java` | `ledger-domain/ledger-domain-service/src/test/java/com/ebenyra/ledger/domain/service/services/JournalCommandServiceTest.java` |

`JournalTest` changed only its package and imports. `JournalCommandServiceTest` also constructs
`JournalCommandServiceImpl`, `PostingLine` and `IntentDeclaration` where it constructed `JournalCommandService`,
`PostingInstruction` and `IntentClaim`. Test methods and assertions are identical. The `domain-service` module declares
the JUnit and AssertJ test dependencies for it.

`RegistryTest` cases that used `ledger` as the legacy example now use `transactions`, the last legacy service, and one
case was added: `ledger` may not return to the legacy layout. The "exactly one module" case now mismatches
`transactions` with `reconciliation`.

## Local note

The aggregator keeps the path of the former module. A `services/ledger/target` left by an earlier build makes SpotBugs
judge the old classes; delete it once after checking out this change.

## Results

Run on the working tree on top of `31abea9`, not committed.

| Check | Result |
|---|---|
| `sh scripts/format.sh` | exit 0 |
| `docker compose run --rm test` (full run with integration tests) | BUILD SUCCESS, 20:59 min; 0 failures, 0 errors, 0 skipped, including 332 architecture tests, `JournalTest` 10, `JournalCommandServiceTest` 9 and 400 in `tests/financial-e2e` |
| `docker build -f services/ledger/Dockerfile .` | exit 0 |
| Markdown lint (Compose `lint` service) | 184 files, 0 issues |

The HTTP, persisted, meter and Flyway pins passed without a change.

Not run: `sh scripts/check-local.sh`, `sh scripts/check-images.sh` and the independent financial review (T5.5).

## Gates and independent review

- Local gate exit 0 on the committed tree (architecture 332 tests, `JournalTest` 10, `JournalCommandServiceTest` 9,
  financial E2E 400, no failures or skips); image gate exit 0 (smoke, coordinated disaster-recovery drill,
  per-database restore, SIGTERM drain, scans and SBOMs).
- Independent financial, security and recovery review against `f8f54e0`: no defects found.
- Review notes, behaviour unchanged: adapters return unmodifiable lists, and enum names are resolved in the row
  mapper after the result set is read.

