# ADR-014 — Private database engine and isolation

- Status: accepted (owner-approved technology direction)
- Date: 2026-11-28
- Owner: Danny Sequeira
- Affects: every persistent service

## Options

PostgreSQL per service (proposed default), document store, shared schema (rejected by the
constitution), analytical engines as service databases (rejected by the proposal).

## Evidence

`postgresql.org/support/versioning` on 2026-11-28: 18 is supported until 2030-11-14 (minor 18.7).
19.0 was released on 2026-11-19 and is deliberately not adopted yet. No workload benchmark was run.

## Decision

- PostgreSQL 18, image pinned by digest.
- One database per persistent service with two roles: `<svc>_owner` (Flyway migrations) and
  `<svc>_app` (least-privilege runtime). `PUBLIC` has no `CONNECT`. No cross-service SQL.
- The sandbox hosts isolated databases in one cluster, as the proposal permits. Production failure
  and resource isolation remain to be evaluated (gate G6).
- Forward-only, versioned Flyway migrations. Redis and other stores are not introduced.

## Consequences, risks and rollback

A shared sandbox cluster is a shared failure domain. Schema rollback is by a new forward migration
or restore; accepted financial facts are never deleted. Backup/restore evidence is tracked in
[implementation progress](../delivery/implementation-progress.md).
