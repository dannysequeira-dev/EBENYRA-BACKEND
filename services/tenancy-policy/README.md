# S01 — tenancy-policy

**Implemented for the synthetic sandbox (Spec 012 checkpoint C1)** | Governance and identity | P0

Not production ready. No production, regulatory, availability or recovery-objective claim.

Source: Backend Architecture and Microservices v0.1 (03), §5, S01; functional mapping
[D01](../../docs/domains/d01.md), [D05](../../docs/domains/d05.md). Contract:
[tenancy-policy.md](../../specs/012-identity-access-tenancy/contracts/tenancy-policy.md), OpenAPI in
[contracts/tenancy](../../contracts/tenancy/tenancy-policy.v1.openapi.json). Operation:
[docs/operations/tenancy-policy.md](../../docs/operations/tenancy-policy.md).

## Authority

Tenant, operator, book, brand, capital pool (identity only, no amount), player realm reference, operator assignment,
jurisdiction binding, declared products, policy bundles and their publication history, host bindings, publication
fences and the organization directory.

## Architecture

Moderate DDD + Hexagonal, one profile-native module (ADR-018, ADR-026). Database `db_tenancy_policy`, own owner, app,
backup and read-only roles. ORM-first hybrid (ADR-027): Jakarta Persistence for the tenant, operator, book, brand and
host aggregates; explicit JDBC for locks, intervals, policy history, receipts, facts, directory, epoch and reads.
Flyway is the only schema authority.

Lock order: stored security epoch (shared), receipt, change request, tenant, operator, policy bundles (by level, then
identifier), book, brand, host, directory head, fences. A command that finds another operator or other bundles after
locking the book starts again, at most three times. What a command has to rewrite is selected after the head is locked,
and the start of an operator or jurisdiction interval is taken after it. A book is created under the head, where the
limits are counted. Protective commands wait up to 4.5 s for a lock; others 3 s.

## API

All under `/internal/v1/tenancy`. Every command carries `idempotencyKey` and `reason`. A change that needs two people
answers `202` with `changeId` and `digest`; another principal decides with `tenancy:change.approve`. Request bodies are
limited to 64 KiB. Another tenant's or book's resource and an unknown one are both `404`.

`tenancy:platform` marks a credential as platform scoped. It is required for tenant commands, platform and
jurisdiction policy, and the decision of those changes. It is how C1 expresses platform scope for a workload
credential, which can otherwise state only pairs of tenant and book.

Tenant-level commands (`org.write`, `domain.write`) accept any book scope of the tenant; book-level commands need the
pair of tenant and book.

## What does not work until later checkpoints

- **No deployed book can leave `DRAFT`.** S02 is not connected: the requester of a two-person change is always
  `UNKNOWN` and the number of usable administrators is unknown. Only tests inject an answer.
- **No deployed host can be verified.** No DNS is read. `EBENYRA_SYNTHETIC_PROOF_SUFFIX` (isolated sandbox only,
  unset by default) makes hosts under a suffix count as proven. No control domains are looked up.
- A suspension reports `SUSPENSION_REQUESTED` and `liveOffers: UNKNOWN`: S14 does not read the fences yet.
- Facts are written to the outbox and not sent.
- Not built: subject security (`GET /subject-security`), brand suspension, operator closure, the tenant recovery mark.
- The temporary caller `sandbox-organizer` prepares an organization and decides nothing. It must have an expiry, its
  default is in the past, and C3 removes it.

## Database guarantees

The runtime role cannot delete or rewrite history: column grants and triggers keep submitted policy versions,
publications, decisions, audit records, facts, receipts and directory records; fences and the directory head only move
forward; a book keeps its realm after the first activation; `change_decision` requires two different people.

Intervals of operator assignment and jurisdiction binding carry exclusion constraints
(`EXCLUDE USING gist (book_id WITH =, tstzrange(valid_from, valid_to) WITH &&)`). Tested result: `btree_gist` is a
trusted extension in the approved `postgres:18-alpine` image; the database owner role creates it in the migration,
without superuser, and the constraints refuse overlaps.

## Row-level security

Enabled on every tenant-owned table, as a second layer under the query predicates (ADR-008). Each transaction names a
tenant or `platform` in the local setting `ebenyra.tenant`; without a name the runtime role sees no tenant row.
Platform mode serves the directory, platform and jurisdiction changes, the reseed and two cross-tenant checks (host
ownership, change lookup). Backup and read-only roles have a read policy, so `pg_dump` needs `--enable-row-security`
(proven by `scripts/tenancy-smoke.sh`).

Limits: the runtime role itself may set `platform`, so this protects against a missing predicate, not against SQL
injection or a stolen runtime password. The owner role is not subject to it. A production deployment has to decide
whether platform mode needs a separate role and pool.

A restrictive `DELETE` policy keeps a tenant from removing a row without tenant; only platform mode or the owning tenant
removes a not yet effective publication.

## Host claims

A claim that was never proven holds nothing against another tenant, expires after 7 days and has no cooling period. A
verified or failing binding is exclusive; after its release another tenant waits 30 days.

## Past instants

`GET /policies/effective` refuses an instant within the last 5 s (`INSTANT_NOT_SETTLED`): a change that started before
it may still be committing.

## Limits

- At most 100 books per tenant and 500 in the deployment, closed ones included (`409 BOOK_LIMIT`). Every suspension,
  publication and reseed was measured within the transaction bound at these limits
  ([c1.md](../../specs/012-identity-access-tenancy/evidence/c1.md)). Raising them needs a design and new measurements.
- The total is shared: tenants that fill it keep others from creating a book.
- A new security epoch rewrites the whole directory in one transaction, bounded at 120 s; concurrent commands answer
  a retryable `500` or `503` meanwhile. Measured with 500 books only.
- The public-suffix check is a small sample, not the Public Suffix List.
- A request body is read into memory (64 KiB at most) after authentication. There is no rate limit per tenant.
- The directory records, brands and hosts have no count limit; only books are limited.
