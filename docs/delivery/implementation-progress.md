# Implementation progress

Checkpoint for anyone, human or model, resuming the work. Read this after `CLAUDE.md`. All evidence
below is from local runs with synthetic data. It is not a production or regulatory claim.

Last updated: 2026-11-30. Branch: `feat/backend-foundation`.

## Where things stand

| Phase | State |
|---|---|
| 001 technology | ADR-013 to 016 recorded. No benchmark, broker or license comparison. |
| 002 F0 foundation | **Not exited.** Only the substrate F2A needs: workspace, private databases, service authentication with tenant scopes, outbox, telemetry, containers. |
| 003 F1 manual markets | Not started. |
| 004 F2A financial kernel | **Kernel and reconciliation implemented and hardened for synthetic funds** (S24, S25, S28, S29). Not exited: see below. |
| Architecture correction | **Gate passed** on 2026-11-30 for all four services ([evidence](#architecture-correction-reconciliation)). Functional expansion resumes only when the owner confirms. |
| 005 to 007 | Not started. |

**Order note.** F2A was started before F0 exit. It depends on F0 only for the substrate above, and
the roadmap asks for the financial kernel before placement. New money intents are refused by every
shipped artifact until S04 and S05 exist, so the open F0 protection work cannot be bypassed.

## What exists

| Path | Content |
|---|---|
| `libs/money` | Exact money ([ADR-006](../adr/ADR-006-money.md)). |
| `libs/platform` | Workload authentication and scopes, correlation, error envelope, command receipts, outbox, strict JSON. |
| `services/wallet` | S24: holds, captures, ledger-confirmed credits. No unheld debit and no balance setter. |
| `services/ledger` | S28: balanced append-only journals and linked reversal. |
| `services/transactions` | S25: persisted sagas, commit decision, leases, recovery, deny-by-default protection guard ([ADR-002](../adr/ADR-002-financial-coordination.md), [ADR-017](../adr/ADR-017-accounting.md)). |
| `services/reconciliation` | S29: Wallet-to-Ledger drift detection, evidence, one-way wallet freeze ([card](../../services/reconciliation/README.md)). |
| `tests/financial-e2e` | Test-only module: four services over HTTP, four databases, network fault proxy. |
| `compose.yaml`, `scripts/` | Local gates ([local quality](../engineering/local-quality.md)). |
| `deploy/` | Sandbox Compose, database provisioning, Prometheus, alerts, Tempo, Grafana dashboards. |

Money API (backend callers only, not yet published as OpenAPI): `POST /v1/money/deposits`,
`/reservations`, `/reservations/{id}/win|loss|payout-confirmation|cancellation`,
`/operations/{id}/reversal`, `GET /v1/money/operations/{id}`. `202` means pending and is not success.

## Pinned versions

Java 25 LTS, Spring Boot 4.1.3 (library versions from its BOM), Maven 3.9 image, PostgreSQL 18,
palantir-java-format 2.103.0, Checkstyle 14.4.0, SpotBugs plugin 4.10.5.0, Prometheus 3.16.0,
Tempo 3.1.1, Grafana 13.3.2, Trivy 0.76.2, Hadolint 2.14.0. Base and tool images are pinned by
digest in the Compose files, Dockerfiles and scripts, except `davidanson/markdownlint-cli2:v0.24.0`.

## Recovery of the interrupted run of 2026-11-29

An autonomous run was interrupted while it hardened the financial core. All of its changes were
uncommitted. Findings:

- **Uncertain operation:** an edit of `config/spotbugs-exclude.xml` chained to a full local gate.
  The edit was applied. The gate kept running after the interrupt and ended with exit 1: 107 of 108
  integration tests passed. The failing test expected the freeze to be permanent, which the new
  governed release replaces. The test database is on `tmpfs` and was removed; no container,
  volume data or Git lock was left behind.
- The dirty tree was saved to the local ref `refs/backup/interrupted-20261129` before any edit.
- **Committed baseline:** commit `2311109`, exported with LF line endings, passed with 32 unit and
  108 integration tests. A first export with CRLF failed the format gate, so `.gitattributes` now
  forces LF for every text file.

The hardening was then completed: tests for every new behaviour, and these corrections: a reserved
idempotency key prefix for expiry commands, a linear orphan lookup, complete history reads when no
page limit is sent, a retryable "limit not configured" failure, and per-reservation isolation of
expiry failures.

## Verification evidence

| Command | Result on 2026-11-29 |
|---|---|
| `sh scripts/check-local.sh` | exit 0: Markdown lint, gitleaks and Hadolint clean; Spotless, Checkstyle, SpotBugs and compiler warnings clean; 35 unit tests and 119 integration tests, 0 failures, 0 skipped |
| `sh scripts/check-images.sh` | exit 0: all smoke checks, per-database restore drill, SIGTERM drain, no fixable HIGH or CRITICAL Trivy finding, SBOMs |
| Deliberate defect (2026-11-28) | With retry command keys made unstable, `RecoveryIT` failed on the reconciliation invariant. The file was restored |

Covered by tests: golden casino and withdrawal flows; duplicate and altered payloads; 12-way
duplicate races; 30-way casino and withdrawal spending race; competing win, loss and cancel;
not-delivered and response-lost faults at 15 remote steps, each also with a Transactions restart
(restart by closing the application context, not by killing the process); blocked and stale-lease
paths; reversal including spent winnings; tenant, book, caller and database isolation; database
guards; a 150-step seeded model check.

### Restore drill

`scripts/restore-drill.sh`, run by the image gate, dumps each database, drops it, recreates it and
restores it. Row counts and content digests of every table matched, no runtime role could connect to
another database, `ledger_app` still had no `UPDATE`, the Ledger guard triggers existed, services
became ready and reconciliation passed over the restored wallet and journal.

**Procedure finding:** database `CONNECT` privileges are not in a single-database dump and must be
re-applied. **Limits:** Wallet and Ledger held rows; the Transactions money tables were empty
because the shipped artifact refuses intents. This is not point-in-time recovery, a consistent
cross-database backup, or an RPO or RTO claim.

## Independent review

An Opus security review of the first kernel version reported 2 High, 3 Medium, 1 Low-Medium and 2 Low
findings, all from static reading.

| # | Finding | Resolution |
|---|---|---|
| 1 High | Credentials not bound to tenant or book | Fixed: explicit scopes per credential; negative tests and smoke check |
| 2 High | Ledger commit validation could be bypassed by the runtime role | Fixed: per-line deferred validation, forced creation transaction id; tests |
| 3 Medium | Wallet and Transactions state rules not enforced by databases | Fixed: guard triggers; tests |
| 4 Medium | Limits evaluated before idempotent replay | Fixed; over-limit win stays held by design |
| 5 Medium | Hold refusal detected by denylist | Fixed: allowlist |
| 6 Low-Medium | Duplicate could be denied by the guard | Mitigated: re-check; narrow window documented in ADR-002 |
| 7 Low | Unexpected failures retried without backoff | Fixed: backoff, counter, oldest-pending alert; no automatic blocking |
| 8 Low | Unauthenticated management port; excess `wallet:open` | Permission removed. Port stays on an internal network (accepted sandbox limitation) |

The same reviewer then re-read the fixes. It confirmed 1, 2, 4, 5 and 7, accepted 8, and reported:

| # | Re-verification finding | Resolution |
|---|---|---|
| N1 Medium | Two updates of one wallet row in a transaction could be explained by one movement | Fixed: one change per wallet per transaction, including across savepoints; tests |
| N2 Medium | Guards covered updates only; rows could be inserted part way through a saga, and holds without funds | Fixed: insert guards; held balance must equal active holds; tests |
| N3 Low | Movements could exist without a balance change; the check lacked an index | Fixed: deferred requirement and index; tests |
| 6 Low | A retry can still be denied before the original commits | **Open.** Unreachable with the shipped guard. The real guard client must not ship before intent or decision is persisted per key ([ADR-002](../adr/ADR-002-financial-coordination.md)) |

N1 to N3 are verified by tests that run each attack; the third pass below re-read them. Every
review was static; none is gate G3.

A third pass reviewed S29. It found no way for a correct system to be reported discrepant, confirmed
N1 and N2 closed and N3 closed apart from R4, and reported:

| # | Finding | Resolution |
|---|---|---|
| R1 Medium | One reconciliation token reached three services and could freeze any wallet | Mitigated: one credential per destination, freeze separated from read. **Open:** the freeze credential holder can still freeze any wallet; Wallet cannot verify the run; no rate limit |
| R2 Medium | Blocked or stuck work let a run pass indefinitely | Fixed: any in-flight wallet makes the run `INCONCLUSIVE`; test with a blocked operation |
| R3 Low | Ledger player-cash lines matching no wallet or another currency are never examined | **Open** |
| R4 Low | Gap in N3: forcing constraints early admitted an unapplied movement | Fixed: movements and holds re-run the balance assertion (`V2`); test |

**The R1, R2 and R4 changes are verified by tests and have not had a further independent review.**

## Independent review of the hardening (2026-11-29)

A static Opus security and financial review of the completed hardening found no Critical or High
defect, and could not construct a case in which real drift is reported `PASSED`. It ran nothing.

| # | Finding | Resolution |
|---|---|---|
| M1 Medium | An older Reconciliation would read truncated pages and freeze correct wallets | Fixed: without a limit the read is complete; test |
| M2 Medium | A resume or release request cannot be rejected or withdrawn, so it occupies the only slot | **Open.** Fails closed; no shipped credential holds the permissions. Needs a rejection state before any grant |
| L1 | Each freeze voids a pending release, which widens the R1 residual | **Open**, part of R1 |
| L2 | The orphan account listing rescans the scope for every page | **Open.** A large scope ends `FAILED`, never `PASSED` |
| L3 | Both digests of a rotating credential share one expiry | **Open** |
| L4 | A missing limit configuration became a lasting verdict | Fixed: retryable. The stored guard message must stay free of personal data when the real guard ships |
| L5 | One unexpected error stopped the expiry batch | Fixed |
| L6 | The expiry clock starts before the hold is confirmed | **Open**, to be decided with the time-to-live (ADR-010) |
| L7 | The `V3` Wallet index blocks writes; old instances fail safely during a rolling upgrade | **Open.** Upgrade with money intents stopped |
| L8 | The management port is outside the transport policy | **Open** |

R3 (orphan Ledger lines) and finding 6 (retry denied before the original commits) are closed. R1
stays mitigated: the freeze credential is now bound to explicit scopes and a freeze can be
released, but Wallet still cannot verify the cited run and there is no rate limit.

## Known defects and limitations

- R1 residual and the open findings M2, L1 to L3 and L6 to L8 above.
- A reconciliation run is synchronous and reads every wallet and every movement; it does not scale
  and needs checkpoints. On a busy scope it will often be `INCONCLUSIVE`. No scheduler.
- Static sandbox bearer tokens over plain HTTP in the sandbox. Without an explicit sandbox switch a
  service refuses to start without TLS. No TLS deployment has been exercised. No revocation (S02).
- No reservation expires in any shipped configuration, because no time-to-live is approved.
- `money:reverse` and the release and resume permissions are granted to nobody.
- A win above the technical maximum cannot be settled until payout caps are decided.
- The Wallet does not verify `journalId` with the Ledger; only an S29 run detects a false one.
- Outbox rows are not published or purged. No broker, inbox or consumer exists.
- The free-text reversal reason is stored in Transactions and could contain personal data.
- Maven has strict checksums but no lockfile or signature verification.
- A shared sandbox PostgreSQL cluster is a shared failure domain.
- Not yet verified: restore with populated Transactions sagas, and recovery after abrupt process
  termination (restart tests close the application context).

## Pending work

F2A exit: S26 cashier with synthetic provider (S27 stub) and fee contract; transaction ticker projection (needs S32, S33, WebSocket gateway); published OpenAPI with a
compatibility gate; operation history queries; restore with
pending sagas; load and recovery measurements; finance review (gate G3).

F0: S01 tenancy and policy; S02 identity (local, Google OIDC with PKCE, MFA, sessions, machine
credential lifecycle); S03 player account; S04 and S05 with deny defaults, then a real
`ProtectionGuard` client; S06, S07; S31, S32 audit and health; API Gateway; WebSocket gateway;
central logs (Loki-compatible); restore coverage for each new database.

- The database guards stop mistakes and simple tampering by a runtime role. A compromised runtime
  role can still write internally consistent rows that reference a journal that does not exist;
  only a reconciliation run detects that.

## Decisions needed from the owner

None of these block the next tasks; each blocks the feature named.

| Decision | Blocks |
|---|---|
| Payoff rounding mode and stake increments (ADR-004, 006) | quote, acceptance and settlement (F2B) |
| Initial house rules; source 01 is not in the repository | F2B rule pack, F4 |
| Resettlement after funds are spent (ADR-007) | negative-balance or debt handling |
| Payout caps and approved limits (ADR-005) | real limits; over-limit wins |
| Chart of accounts approval and pending-wager account (ADR-017) | sportsbook capture at acceptance, G3 |
| Reservation expiry, thresholds and SLOs (ADR-010) | expiry, approved alerting |
| Idempotency and receipt retention (ADR-011) | any purging; see ADR-002 warning |
| Google OAuth client for a non-production project | live OIDC verification (a stub issuer can test the protocol) |

## Next action

The architecture correction is complete:

1. Done: [ADR-018](../adr/ADR-018-architecture-patterns.md), the engineering standards, the skills
   and the profile on all 35 service cards.
2. Done: the [ArchUnit gate](../engineering/architecture-testing.md) with controlled violations, and
   characterization tests of the persisted and published formats, captured before any refactor.
3. Done: Wallet, Ledger, Transactions and Reconciliation, each with the full gates, static Opus
   review and its own commit. The migration exemption list is deleted, so every service is under
   every layer rule.

Owner confirmation is required before functional expansion resumes. Nothing has been pushed.

After the gate: published OpenAPI with a compatibility gate, restore with populated and pending
sagas, abrupt process termination, the open review findings (M2 first), then S26 and S27, then F0.

## Architecture correction: Wallet

### Recovery of the second interruption (2026-11-29)

The session that refactored the Wallet passed both gates after its last edit and then hit a usage
limit before its independent review ran. A later session on another model provider applied an
incomplete Ledger refactor: 13 files that did not compile. Before any edit, the whole dirty tree was
saved to the local ref `refs/backup/recovery-20261129b`, and the Ledger work was parked in a Git
stash so that the Wallet was validated and committed alone. No gate or review result of that later
session was found.

### Independent review

Two static Opus reviews ran: money and security equivalence against commit `1c2f5d4`, and ADR-018
conformance. Neither ran any code. The first found no Critical, High or Medium regression in
transactions, locking, money, idempotency hashes, receipts, outbox facts, permissions or the HTTP
surface.

| Finding | Resolution |
|---|---|
| The composition-root rule enforced less than documented | Fixed: technical ports, shared mechanisms, network types, messaging and method references; controlled violations |
| Types nested in a technical port passed the domain rule | Fixed; controlled violation |
| Three rule narrowings were not recorded | Fixed in [architecture testing](../engineering/architecture-testing.md) |
| A port could also be implemented in `config` | Fixed; controlled violation |
| The new fixture showed that the port rule compared classes across two imports, so port fixtures could fail for the wrong reason (production runs were not affected) | Fixed: compared by name |
| The aggregate accepted any hold | Fixed: a hold carries its wallet and the aggregate refuses a foreign one; test |
| Hold end and release approval were unconditional writes | Fixed: conditional with a row count check |
| The dangerous-grant startup rule could be skipped under lazy initialization | Fixed: always eager |

The architecture reviewer then re-read the fixes and confirmed the three required ones closed. Its
two new findings (method references; messaging banned from inbound adapters) were then fixed and are
verified by the gate only.

**Open, none changes behavior today:**

- Permission checks are split between controllers and use cases, as before the refactor.
- Several statements rely on the preceding scoped lock and carry no tenant or book predicate, as
  before.
- An audit without a page limit is unbounded, as before.
- Release maker-checker compares credential names, not people.
- A version-check failure would answer `500`; it is unreachable while every write follows a lock.
- Reads now enforce domain invariants, so the matching database constraints are load-bearing.
- The event port takes a state and a fact separately; `WalletRepository` has two `save` overloads.
- The composition-root rule does not see work done through the service's own ports or use cases,
  `java.nio` channels, or a technical port implemented in `config`.
- Inbound adapters have no rule against publishing to a broker. Add one with the first broker.
- The Rich and Moderate profiles are checked by the same rules.
- ADR-018 section 1 still allows the whole shared core in `domain`; the rule is stricter.

### Evidence

| Command | Result on 2026-11-29 |
|---|---|
| `sh scripts/check-local.sh` | exit 0: 49 unit, 62 architecture and 130 integration tests, 0 failures, 0 skipped |
| `sh scripts/check-images.sh` | exit 0: smoke checks, per-database restore drill, SIGTERM drain, no fixable HIGH or CRITICAL finding, SBOMs |

## Architecture correction: Ledger

The incomplete Ledger refactor found at recovery was not patched. An Opus analysis found that it
could not compile or start, that every journal read and post would fail in a value constructor, and
that it changed the JSON type of the journal `currency`. It was rebuilt from that analysis. The
original stays in the local ref `refs/backup/recovery-20261129b`.

Four characterization tests (journal response values, reversal error order, replay and conflict,
position field sets and limits) were added first and passed against the committed Ledger.

The local gate then found two defects in the new design: SpotBugs `EI_EXPOSE_REP2` on the repository
port (one exact-type exclusion, as for the Wallet) and a package cycle between the application and a
read port (the port now returns domain types).

A static Opus financial and security review, which ran nothing, found no Critical, High or Medium
regression and nothing that had to change before commit.

**Open, from that review, none a change of behavior:**

- The request body binds to the domain record `PostingInstruction`; the contract tests guard its
  field names.
- The event publisher takes the journal and the event, and uses only the type of the event.
- `PlayerCashMovement` and `PlayerCashReference` are read values without invariants in `domain`.
- `JournalEntry` and `Journal.stored` do not validate; the database guards still apply at commit.
- No test replays a reversal, races two posts, or pins a literal hash written by the old code.
- As before: the running balance can overflow depending on line order; a position beyond the `long`
  range answers `500`; an unpaged journal history is unbounded; the line query relies on the scoped
  header query; permissions are checked in the controller.

| Command | Result on 2026-11-29 |
|---|---|
| `sh scripts/check-local.sh` | exit 0: 66 unit, 70 architecture and 134 integration tests, 0 failures, 0 skipped |
| `sh scripts/check-images.sh` | exit 0: smoke checks, per-database restore drill, SIGTERM drain, no fixable HIGH or CRITICAL finding, SBOMs |

## Architecture correction: Transactions

Eleven characterization tests were added first and passed against the committed service: the shipped
guard refusing new intents while obligations settle, validation precedence, stored verdicts, the
retryable pending decision, step receipts, journal line order, reversal commands for every net
direction, rejected and resumed facts, counter tags, expiry identity and unsafe startup
configuration.

The saga decisions are now domain code. The guard port returns a typed verdict, and the HTTP step
adapter refuses to run inside a database transaction. The recovery and guard tests follow the moved
types.

Two static Opus reviews ran nothing. The money and settlement review found no difference in any
amount, direction, journal line, bound or request hash. The saga and security review found nothing
that had to be fixed and one new Medium hazard: the typed verdict admitted an intent on a missing
answer. It could not happen with the shipped guard. It is fixed: only an explicit permission
admits, with a test that failed before the fix.

**Open, from those reviews:**

- The reconciliation permission of the in-flight query is checked only in the controller, as before.
- The finished-operations counter is incremented before commit, as before.
- A stored denial whose HTTP status no error kind stands for now fails the replay with `500`. No
  release has stored such a status.
- `AmountBounds` relies on the configuration binding to validate its maximums.
- **For the owner:** ADR-018 records the commit decision point as the multi-aggregate transaction.
  Settlement also ends the operation, its reservation and its outbox fact in one transaction, as it
  did before. The accepted ADR has not been edited.

| Command | Result on 2026-11-29 |
|---|---|
| `sh scripts/check-local.sh` | exit 0: 74 unit, 78 architecture and 145 integration tests, 0 failures, 0 skipped |
| `sh scripts/check-images.sh` | exit 0: smoke checks, per-database restore drill, SIGTERM drain, no fixable HIGH or CRITICAL finding, SBOMs |

## Architecture correction: Reconciliation

Six characterization tests were added first and passed against the committed service: a failed
freeze, a second run over a frozen wallet, run visibility by scope, listing validation order, stored
totals, evidence, facts and metrics, and the inconclusive facts.

The run verdict, orphan matching and wallet readings are now domain code. The sources are four ports
of one HTTP adapter, which refuses to run inside a database transaction. New unit tests cover the
rules against a wrong freeze or a false pass, including orphan matching in another currency, which
no test covered before. With the last service refactored, the architecture migration ratchet and
the transitional `ApiException` are deleted, and two unused SpotBugs exclusions are removed.

A static Opus security review, which ran nothing, found no Critical, High or Medium regression and
nothing that had to change before commit. Its orphan test gap is closed.

**Open:** no test calls a source inside a transaction to prove the adapter refuses it. As before:
the freeze sends no correlation header; confirmed wallets already being checked may still be frozen
after a run fails; a failed finish leaves a `RUNNING` row; a failed mark leaves evidence of a frozen
wallet that says it was not frozen; no startup rule requires the four source tokens to differ.

| Command | Result on 2026-11-30 |
|---|---|
| `sh scripts/check-local.sh` | exit 0: 81 unit, 86 architecture and 151 integration tests, 0 failures, 0 skipped |
| `sh scripts/check-images.sh` | exit 0: smoke checks, per-database restore drill, SIGTERM drain, no fixable HIGH or CRITICAL finding, SBOMs. Run before the last test-only addition |

Every review of the correction was static; none is gate G3.

## Tooling notes

- In Git Bash, set `MSYS_NO_PATHCONV=1` when passing container paths to `docker`.
- `jqwik` is not used; property tests are seeded JUnit tests.
- Refresh the graph with `pwsh -File ~/.claude/scripts/graphify-refresh.ps1` after structural changes.
