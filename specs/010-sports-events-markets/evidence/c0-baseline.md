# C0 — Baseline and plan evidence (2026-12-23, synthetic/development only)

## Base

| Item | Value |
| --- | --- |
| Branch | `feat/spec-010-sports-events-markets` |
| Base commit | `cc8d6dd8e21f5b00eb3a3028b8e631b2a92099ba` (= `origin/main`), PR #10 squash merge |
| Base tree | `b31e726e457a0ec5ca4c44fb1f33baad87779682` |
| Checked PR head | `096b5b00d959934865d3154bbfe3fc0fda7a054e`, same tree as the base |
| Publication evidence | `.git/ebenyra-quality/evidence/096b5b0…`: `local_rc=0`, `image_rc=0`, `result=passed`; matches the merge message |
| Hooks | `core.hooksPath=.githooks` |
| Docker | server 29.9.2, 10.4 GB, 12 CPUs; no container running at start |
| Initial untracked | only `specs/010-sports-events-markets/` |

The gate results above are the recorded results of the predecessor head. They were not rerun at C0.

## Authorities

Constitution; ADR-013, 014, 015, 018, 026, 027; `docs/architecture/service-profiles.json`;
`docs/engineering/{modular-service-architecture,architecture-testing,local-quality,container-platform}.md`; service cards
S06, S07, S10 (S14, S35 for boundaries only); domains D06, D07, D10, D11; `docs/delivery/gateway-realtime.md`;
`docs/architecture/flows-and-contracts.md`; release blocker RB-7.

## Modules

| Service | Profile, persistence | Layout |
| --- | --- | --- |
| S06 `sports-catalog` | Light DDD, ORM-first | one module: `domain`, `application(.port)`, `adapter.in.web`, `adapter.out.persistence`, `config` |
| S07 `event-lifecycle` | Rich DDD, JdbcClient | domain-core, domain-service, application, dataaccess, integration, container |
| S10 `market-catalog` | Rich DDD, ORM-first | same as S07 |

No messaging module, broker, relay or consumer.

## API sketch (internal, bearer workload credentials)

Every request names `tenantId` and `bookId`, authorized by `Caller.scope`; catalog data is keyed by tenant. Mutations carry
`idempotencyKey`, `reason` and, for updates, `expectedRevision`.

S06, `catalog:read` / `catalog:write`; `{kind}` is `sports`, `competitions`, `seasons` or `participants`:

- `POST /internal/v1/catalog/{kind}` (DRAFT revision 1)
- `POST /internal/v1/catalog/{kind}/{id}/revisions`
- `POST /internal/v1/catalog/{kind}/{id}/revisions/{revision}/activation`
- `POST /internal/v1/catalog/{kind}/{id}/archive`
- `GET /internal/v1/catalog/{kind}/{id}[?revision=]`, `GET /internal/v1/catalog/{kind}?parentId=&limit=&after=`

The sport revision document holds scoring, the period hierarchy, game-event types and statistics, so one revision number
pins the whole schema. A season revision lists member participants; a team revision lists its roster.

S07, `events:read` / `events:write`:

- `POST /internal/v1/events`, `POST /internal/v1/events/{id}/status`, `POST /internal/v1/events/{id}/schedule`
- `POST /internal/v1/event-relationships`
- `GET /internal/v1/events/{id}[?revision=]`, `GET /internal/v1/events/{id}/history`
- `GET /internal/v1/events?view=ALL|LIVE|UPCOMING&status=&sportId=&competitionId=&seasonId=&startFrom=&startTo=&limit=&cursor=`
  (`view` together with `status` is refused)

S10, `markets:read` / `markets:write`:

- `POST /internal/v1/market-types`, `POST /internal/v1/market-templates` (with revision and activation as in S06)
- `POST /internal/v1/markets`, `POST /internal/v1/markets/{id}/definition`, `POST /internal/v1/markets/{id}/archive`
- `GET /internal/v1/market-templates?sportId=&periodCode=`, `GET /internal/v1/markets?eventId=`,
  `GET /internal/v1/markets/{id}`

## Authorization, transactions, data

- Deny by default; explicit scopes required for every caller (`CallerPolicy.requireExplicitScopes`).
- One local transaction holds state, history, tenant-keyed receipt and outbox facts. Owner lookups (S07 to S06, S10 to S06
  and S07) happen before it, with timeouts, and refuse an open transaction.
- No recovery admission: these services hold no financial state and do not import the fence.
- Each service owns its outbox table. Event IDs are derived from tenant, aggregate, type and version.

## Migration, restore and verification

- One initial `V1` migration per new database; checksums in `evidence/flyway-sha256.txt`. The spec 008 manifest stays
  byte-identical and the history test requires the union.
- New `catalog-postgres` cluster and network in the sandbox; `scripts/catalog-restore-drill.sh` restores each new database
  alone. The financial cluster, DR manifest and drills are unchanged.
- Verification: unit and property tests; real PostgreSQL and HTTP tests in a new `tests/catalog-e2e`; ArchUnit and
  module graph registration; both gates on the exact final commit.

## Risks and rollback

As in `plan.md`. In addition: the first ORM use in the repository (shared transaction with JdbcClient must be proven on
real PostgreSQL); every commit runs the full local gate. Rollback is dropping the feature branch; no existing database or
volume is touched.

## Predecessor review

Three read-only reviews by separate agents (static reading; not a certification) and baseline tests, 2026-12-23.

| Review | Result |
| --- | --- |
| Architecture | Spec 009 writers correctly bound; finding F1; Spec 010 boundaries do not block |
| Security | No technical blocker; F1 needs an owner decision before C1 |
| Operator/recovery | No operational defect; asked for baseline evidence and status reconciliation |

### Baseline evidence for the Spec 009 tests

`RecoveryEpochBindingIT` in a detached, discarded worktree of `cc8d6dd`, real PostgreSQL, lint and static analysis
skipped for the mutant only. Nothing of it was committed.

| Guard removed | Result |
| --- | --- |
| `BoundRecoveryWrite` comparisons and the `SenderEpoch` check of `JdbcAdmissionGate` | 6 run, 5 fail |
| Incident and epoch match of the outbound reassertion lease in `HttpSagaSteps` | 6 run, 2 fail (the sixth test among them) |

Every one of the six tests failed with a guard removed. The unchanged tree was not rerun here; its recorded gate result
is the predecessor evidence above.

### Spec 008

`fab77b3` has recorded passing gates (`local_rc=0`, `image_rc=0`) and its tree `572375a8e268889ed4b68c0bc0a0cd989b4e8802`
equals the tree of the merged `0d6f367`.

### Open: F1, Reconciliation recovery runs are not bound to the admitted context

`services/reconciliation/.../application/ReconciliationService.java`: `recoveryRun` reads `epochs.currentEpoch()` before
admission; the start and finish writes (`admittedRun(RECONCILE)`) and the finding and freeze-record writes compare
neither incident nor epoch with the admitted context. `stillInEpoch` is a check outside the finishing transaction. A
local run record can therefore say `PASSED` for epoch N and commit under N+1. Both reviewers found it contained: the
control plane refuses evidence of another incident or epoch, and no path to a wrong reopening or money effect was found
(the effect of a stale freeze baseline was not traced). It is the defect class of Spec 009 but is not one of its
enumerated items and was not registered. Spec 010 changes no financial code, so it is registered in the release
blockers and **the owner decides: fix first, or defer and proceed**. C1 has not started.

### Other findings, registered and non-blocking

`SenderEpoch.matches` accepts an admission with no bound sender, so a new effect endpoint outside the filter paths would
not be checked; the recovery binding architecture rule is structural and covers Transactions only; no
`JdbcAdmissionGateTest` case for a sender mismatch; delayed-request race tests cover Wallet hold and Ledger post only;
`docs/operations/disaster-recovery.md` does not describe `RECOVERY_EPOCH_MISMATCH` or a mid-run `INCIDENT_MISMATCH`.

## Consuming catalog references (from the C1 review; S07 and S10 follow this)

A reference is usable for something new only when the entry is not archived, the named revision equals
`activeRevision`, and the sport, competition and season are each usable: an archive does not cascade, a superseded
revision still reads `ACTIVE`, and a read without `revision` falls back to a draft when nothing is active. There is no
multi-identity read, so S07 bounds the roster it validates and its total time. A measure's clock basis is that of its
listed periods; an empty list means the whole contest.
