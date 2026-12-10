# F2A — financial kernel
Status: proposed; owner approval required. Dependency: 002.

## Scope and authorities
S24–S29; S27 sandbox stub only; ADR-002/006/007/017.

## Functional requirements
Exact currency amounts, wallet holds/capture/release, transaction intents, append-only double-entry journal, cashier synthetic deposit/withdrawal, reconciliation; private DB per service. Persist step receipts and idempotency.

## Non-goals
No external money movement; no implementation before accounting and saga ADR approval.

## Acceptance criteria
Balanced journals per currency; one economic effect for duplicate request; no overspend under concurrency; crash after each step recovers or compensates; discrepancies visible and block affected operation.

## Governance
Constitution, service cards, approved ADRs and applicable source references govern. No invented endpoints, house rules, performance claims or production approval. See [plan](plan.md) and [tasks](tasks.md).

## Mandatory owner scope
Cashier is a launch requirement, including deposit/withdrawal intent, method, fee, available/reserved balance, provider-status recovery and auditable transaction history. Implement shared reservation, finalization, cancellation and inquiry semantics for sportsbook and casino through S25/S24/S28; integrate S32/S33 scoped transaction ticker projection. See [casino protocol](../../docs/delivery/casino-integration.md). No external real money without provider/compliance approval.

## Architecture profile

Every service in this slice follows [ADR-018](../../docs/adr/ADR-018-architecture-patterns.md) and
the profile on its service card. The ArchUnit gate
([architecture testing](../../docs/engineering/architecture-testing.md)) must pass, with each new
service registered, before the slice can exit.
