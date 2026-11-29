# Implementation progress

Checkpoint for anyone, human or model, resuming the work. Read this after `CLAUDE.md`. All evidence
below is from local runs with synthetic data. It is not a production or regulatory claim.

Last updated: 2026-11-28. Branch: `feat/backend-foundation`.

## Where things stand

| Phase | State |
|---|---|
| 001 technology | ADR-013 to 016 recorded. No benchmark, broker or license comparison. |
| 002 F0 foundation | **Not exited.** Only the substrate F2A needs: workspace, private databases, service authentication with tenant scopes, outbox, telemetry, containers. |
| 003 F1 manual markets | Not started. |
| 004 F2A financial kernel | **Kernel and reconciliation implemented for synthetic funds** (S24, S25, S28, S29). Not exited: see below. |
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

## Verification evidence

| Command | Result on 2026-11-28 |
|---|---|
| `sh scripts/check-local.sh` | exit 0: Markdown lint 0 issues; gitleaks no leaks; 4 Dockerfiles pass Hadolint; Spotless, Checkstyle, SpotBugs and compiler warnings clean; 32 unit tests and 108 integration tests, 0 failures, 0 skipped |
| `sh scripts/check-images.sh` | exit 0: non-root and ready; 401 unauthenticated; 403 outside tenant scope; shipped artifact refuses a deposit with 503; a live reconciliation run passes; Prometheus scrapes 4 targets; wallet traces in Tempo; Grafana dashboard provisioned; structured logs without sandbox tokens or passwords; SIGTERM drain; no fixable HIGH or CRITICAL Trivy finding; logical dump, drop and restore of all four databases (below); CycloneDX SBOMs |
| Deliberate defect | With retry command keys made unstable, `RecoveryIT` failed on the reconciliation invariant. The file was restored. This led to the per-operation uniqueness defences. The defect check was run before those defences and the review fixes. |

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

## Known defects and limitations

- R1 residual and R3 above.
- A reconciliation run is synchronous and reads every wallet and every movement; it does not scale
  and needs checkpoints. On a busy scope it will often be `INCONCLUSIVE`. No scheduler.

- Static sandbox bearer tokens over plain HTTP. No mTLS, token expiry, rotation or revocation (S02).
- No resolution workflow for blocked operations; blocking is deliberately irreversible.
- No reservation expiry: an abandoned hold stays until cancelled.
- `money:reverse` is granted to nobody; maker-checker does not exist.
- A win above the technical maximum cannot be settled until payout caps are decided.
- The Wallet does not verify `journalId` with the Ledger; only an S29 run detects a false one.
- Outbox rows are not published or purged. No broker, inbox or consumer exists.
- The free-text reversal reason is stored in Transactions and could contain personal data.
- Maven has strict checksums but no lockfile or signature verification.
- A shared sandbox PostgreSQL cluster is a shared failure domain.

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

1. Publish the money and reconciliation APIs as OpenAPI with a contract and compatibility gate.
2. S26 cashier with a synthetic provider stub (S27). Fees stay zero until approved.
3. Close R3, and include the unreviewed fixes (R1, R2, R4) and the restore drill in the next
   independent review.
4. Extend the restore drill to populated Transactions sagas, including restore with work pending.
5. Then F0, starting with S01 and S02, followed by a real `ProtectionGuard` client (S04, S05) that
   persists the guard decision per idempotency key (ADR-002).

## Tooling notes

- In Git Bash, set `MSYS_NO_PATHCONV=1` when passing container paths to `docker`.
- `jqwik` is not used; property tests are seeded JUnit tests.
- Refresh the graph with `pwsh -File ~/.claude/scripts/graphify-refresh.ps1` after structural changes.
