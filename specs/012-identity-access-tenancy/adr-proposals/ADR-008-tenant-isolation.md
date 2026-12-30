# ADR-008, part (draft) — Tenant isolation of the identity services

Status: **draft, pending owner approval** (D012-9). Covers S01, S02, S03 and what they imply for others.

## Options

| Option | For | Against |
| --- | --- | --- |
| Shared deployment, tenant in every key | As every service works today; one operation to run | A missing predicate can leak; needs tests and a second layer |
| Database for each tenant | Strong separation, separate restore | Operation grows with tenants; platform staff and directory span them anyway |
| Deployment for each tenant | Strongest | A product and cost decision that nobody has made |

## Proposal

Shared deployment, with:

1. `tenant_id` in every table that belongs to a tenant and in every unique key and index of it.
2. Repositories take the scope as a required argument. A query without one does not compile, except for the named platform
   queries.
3. Composite foreign keys, so that a row cannot point into another tenant.
4. PostgreSQL row-level security as a second layer is **evaluated in C4** in S03, whose tables hold most personal data. It needs the
   tenant set for each transaction and a role that does not own the tables. If its cost to the pool and to tests is
   not justified, the reason is recorded and points 1 to 3 and 5 stand alone.
5. For each endpoint a generated test with two tenants asks for the other tenant's identifier and expects `404`.
6. Rate, places and audit are counted by tenant.

A later move of a tenant to its own deployment is possible because identifiers are UUIDs and every row names its tenant.
Restoring **one** tenant from a shared database is not possible without affecting others. This is a limit of the proposal.
