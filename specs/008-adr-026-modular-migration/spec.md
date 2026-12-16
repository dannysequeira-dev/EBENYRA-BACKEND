# Spec 008: ADR-026 modular architecture migration

Status: **approved by the owner on 2026-12-13**, with the clarifications incorporated below. The approval authorizes
C0 to C9 on the migration branch. It is not a G3/G6 sign-off, a production claim or a real-money authorization.
Baseline: `main` at `f8f54e0fc1bcf7a320b2608e1122d2a3127922cd`. Branch: `refactor/adr-026-modular-architecture`.

Authority: [ADR-026](../../docs/adr/ADR-026-modular-service-architecture.md),
[ADR-027](../../docs/adr/ADR-027-service-persistence-strategy.md), ADR-018 (with Amendment 1), ADR-020,
the [modular standard](../../docs/engineering/modular-service-architecture.md) and the
[migration handoff](../../docs/delivery/architecture-migration.md).

## Scope

Structural migration of the existing backend to the approved modular layout. No behaviour, contract,
schema, financial rule, runtime, broker or persistence technology change.

| ID | Story | Services or areas |
|---|---|---|
| S008-1 | Shared code is split into pure common modules and technical infrastructure modules; `libs/` is removed | `libs/money`, `libs/platform` |
| S008-2 | The architecture gate understands profiles, nested Maven modules, shared boundaries and the module dependency graph, with positive and controlled-negative fixtures | `tests/architecture` |
| S008-3 | Wallet is the reference modular Rich service | S24 |
| S008-4 | Ledger is a modular Rich service | S28 |
| S008-5 | Transactions is a modular Rich service, with an outbound integration module | S25 |
| S008-6 | Reconciliation and Recovery Control keep their moderate profile and work against the new shared modules | S29, Recovery Control |
| S008-7 | No legacy Rich layout allowance remains; documentation and Graphify scope describe the actual result | all |

## Decisions

| ID | Decision |
|---|---|
| D008-1 | Pure signature and trust types go into an isolated pure module, `common/java/common-recovery-trust` (owner decision, 2026-12-13). |
| D008-2 | Each Rich container module keeps artifactId `ebenyra-<service>`; aggregators are `ebenyra-<service>-service` (owner decision, 2026-12-13). |
| D008-3 | No empty or speculative modules: no `saga`, `inbox`, `messaging`, `observability` or `contracts/` directories, and no Kafka or broker. |
| D008-4 | Application services become an interface plus a separate `Impl`; persisted representations are separate `Row` types with mappers. |
| D008-5 | The container wires adapters explicitly through constructors; no component scanning across modules. |
| D008-6 | For the routine scheduling rule, incident recovery is evidence, run tickets, reassertion, restore, quarantine, lift, reopening, compensation and unfinished-operation resolution, plus everything in `common-recovery-trust`. Retrying unfinished pending operations (`SagaRecoveryService`, driven by `RecoveryWorker`) is ordinary saga processing although its name contains "Recovery"; the rule names that one type. |
| D008-7 | Domain-service uses no Spring at all, stereotypes included; the container wires every use case. This is stricter than ADR-026 permits, not an exception to it (recorded after the C3 architecture review). |
| D008-8 | `domain.service.policies` holds the service-owned permission names shared by inbound adapters, application use cases and container configuration; it knows only the JDK and common-domain (owner decision, 2026-12-15). |
| D008-9 | `integration.guard` holds concrete outbound protection-guard implementations, such as the fail-closed `UnavailableProtectionGuard` (owner decision, 2026-12-15). |
| D008-10 | `WalletCommandService.captureAmounts` is the application boundary operation that preserves validation semantics without exposing service-owned core types or duplicating domain rules (owner decision, 2026-12-15). |

## Invariants (compatibility surfaces)

Each must be unchanged and is pinned by a test or manifest.

| Surface | Pin |
|---|---|
| HTTP paths, request and response JSON, status codes, error codes | characterization goldens (task T1) |
| Flyway history and checksums | all 57 files against `evidence/flyway-sha256.txt` with an unambiguous old-to-new path mapping: no changed byte, no missing and no duplicate migration |
| Persisted enum values; `AdmissionMode` names (written to the `ebenyra.admission` setting and matched by SQL triggers) | existing database and E2E tests |
| Exact money | `Money` moved unchanged, `MoneyTest` |
| `DerivedId` and `RequestHash` bytes | `ContractFreezeIT`, `GovernanceIT`, golden vectors |
| Stored command receipts (record component names are read back from JSON) | receipt snapshot test |
| Outbox event names, versions and payloads | outbox snapshot test |
| Signed statement bytes and verification | existing trust tests, moved unchanged |
| Lock order, conditional writes, transaction boundaries | SQL text moved verbatim; `TransactionBoundaryIT`, `FenceRaceIT`, `AbruptTerminationIT` |
| Metric and alert names and labels | characterization of registered meters |
| Spring bean names, qualifiers and configuration behaviour | bean inventory; where an implementation class or package must change, an explicit old-to-new mapping |
| Image names `ebenyra/<service>:local`, exec jar name, database ownership | `check-images.sh` |

ADR-018 multi-aggregate transactions that must stay atomic: the S25 decision point
(`MoneyService.submit`) and the settlement transaction (`SagaEngine.finish`, reached from `advance`
and `reject`). No remote call or publication inside an open transaction.

## Acceptance

- All ADR-026 module boundaries are physical Maven modules with the dependency matrix enforced on
  effective and transitive graphs; only container modules are executable.
- Every module is registered and inspected; no rule can pass on zero classes where classes exist.
- No legacy Rich layout allowance remains.
- Behavioural coverage does not decrease: every baseline assertion, parameterized case, property,
  concurrency, fault-injection and recovery test is preserved. The 1,235 executed tests and the 964
  inventory entries are different measurements; neither a matching inventory nor a higher total is
  sufficient evidence. Every moved or renamed test is listed in an explicit relocation mapping, and a
  changed test body is reviewed.
- `sh scripts/check-local.sh` and `sh scripts/check-images.sh` exit 0 on the exact final commit.
- Independent architecture, security and financial reviews of the final implementation itself; confirmed critical, high
  and correctness findings fixed.
- Clean worktree; no push or merge without owner authorization.

## Non-goals

New features or services; ORM adoption; new languages, frameworks or brokers; hosted CI; frontend;
global developer configuration; G3 or G6 sign-off, production readiness or real-money approval.

## Exception ledger

| # | Exception | Reason | Enforced by |
|---|---|---|---|
| E1 | Transactions domain-service depends on `common-recovery-trust` | existing lift and reopen verification in its use cases; the module gains no recovery authority, private-key custody, network, persistence or other technology | module graph allows this edge only for Transactions |
| E2 | The Transactions inbound module has `application.metrics`, holding only `BacklogGauges` | a metrics scrape pulls the saga backlog through an input port, which is inbound; the outbound `MicrometerMoneyMetrics` adapter is in `transactions-integration`, its port in domain-service and its wiring in the container | placement rule names that one class |
| E3 | Infrastructure edges `outbox -> platform` and `recovery-admission -> platform` | correlation key and transport policy reuse | registered edges only |
| E4 | Two multi-aggregate local transactions (ADR-018 and Amendment 1) | unchanged recorded exceptions | boundary tests |
| E5 | No saga, inbox, messaging, observability or contracts modules | no current responsibility | registry |

A new exception requires an update to this ledger and owner review; rules are never weakened or
excluded to pass.

## Unknowns and open items

- Recovery Control verifies trust documents through its own domain types, while `RecoveryTrust` and
  `RecoveryApproval` are used only by shared verification and the test control plane. Whether this is a
  deliberate duplication is not resolved here; this migration moves both and merges neither.
- `LiftVerifier` is absent from the current admission list while `ReopeningVerifier` is listed. The
  gate checkpoint adds `LiftVerifier` (no domain depends on it today), keeps the recovery boundaries at
  least as strict, and refuses routine scheduling any dependency on `common-recovery-trust`.
- Release blockers in [release-blockers.md](../../docs/delivery/release-blockers.md) stay open.

## Amendment 1 (2026-12-15): final acceptance corrections

The owner reviewed PR #9 at `44ce7e5`, accepted the physical migration and the architecture direction, and withheld merge
approval until focused corrections are complete. Authorized scope, in the order of the owner message:

1. A narrowly scoped security correction of the quarantine lift: the lift is written under LIFT admission, which
   precedes database work in the transaction that performs the new write; the authorized incident, epoch and the
   admitted context agree without separate monitor reads; the architecture rule refuses every unadmitted
   `UnitOfWork` entry point (`required`, `run`, `call`), with no exception. A change in refusal precedence is allowed
   only where needed to fail closed and is recorded (previous and corrected behaviour). Any schema change or forward
   migration needs a separate owner approval; the 57 existing migration files are never modified.
2. The deviations are closed: the Wallet receipt representation moves to wallet-dataaccess behind a port; Ledger and
   Transactions DTOs stop exposing service-owned domain-core types (a recorded exception only where a value type is
   genuinely preferable); semantic-package checks follow the standard and permission constants move; the persistent
   service parent no longer gives every module every infrastructure dependency, and the gate detects unintended
   inherited dependencies.
3. Accepted limitations, recorded as follow-ups and not changed here: the status-to-HTTP table copy in
   `IntentDecisionRowMapper` (its compatibility test stays), the row lock timeout answer, the resume answer for a
   completed operation, the large-amount validation answer and the sandbox credential sharing.
4. `.claude/skills/` and engineering documents match the implemented architecture (no user-global changes).
5. Fresh independent architecture and security/recovery reviews of the corrected code (financial if monetary
   coordination is affected), then both gates, the disaster-recovery and restore drills and a clean-repository build
   on the exact final commit, serially. Publication to PR #9 with `sh scripts/push-checked.sh origin
   refactor/adr-026-modular-architecture`; no replacement PR and no merge.

Non-goals are unchanged. No G3/G6, production or real-money claim.

## Amendment 2 (2026-12-15): final owner acceptance of PR #9

The owner accepted the migration and Amendment 1 in principle and approved decisions D008-8 to D008-10 above. A focused
read-only review of the changes from `70e7842` to `af7faf9` closes the review gap of the closure report. The recovery
findings that remain (epoch binding in `QuarantineServiceImpl` and `ReassertionServiceImpl`, the retry of
`LIFT_NOT_STATED`, the optional database check of `lift_epoch`) are acknowledged but not accepted as permanent
limitations: they stay registered in `docs/delivery/release-blockers.md`, the epoch-binding defects must be addressed
before new functional service development begins, and a separate scope is prepared in
`specs/009-recovery-admission-hardening/scope.md`. Nothing of that is implemented in PR #9, and no database migration is
authorized.

