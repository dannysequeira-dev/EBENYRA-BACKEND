# F3 — provider integrations and extended operations
Status: proposed; owner approval required. Dependency: 005.

## Scope and authorities
S08/S20/S21/S27/S30, S13 extensions; ADR-003/005/009/010/011/015.

## Functional requirements
Feed observations, provider identity mappings, data provenance, stale suspension, verified PSP callbacks, casino adapter, line profiles, promotions and player protection-safe operations. Split into provider-specific child specs.

## Non-goals
No production provider or promotions without contract, legal and independent approval; no hidden eligibility overrides.

## Acceptance criteria
Replay/duplicate callbacks idempotent; stale feed affects only dependent markets; provider secrets isolated; reconciliation, licensing and protection checked.

## Governance
Constitution, service cards, approved ADRs and applicable source references govern. No invented endpoints, house rules, performance claims or production approval. See [plan](plan.md) and [tasks](tasks.md).

## Mandatory launch integration
S30 casino/generic integration registry, S02 integration-specific credentials, iframe launch URL configuration, one-time player launch token and server-to-server wallet operations are required before launch. A synthetic reference integration must demonstrate provision, rotate/revoke, launch, player/balance inquiry, reserve, win/loss finalization, void/recovery and operational visibility. See [protocol](../../docs/delivery/casino-integration.md). Production activation is gated independently; no real vendor assumed.

## Architecture profile

Every service in this slice follows [ADR-018](../../docs/adr/ADR-018-architecture-patterns.md) and
the profile on its service card. The ArchUnit gate
([architecture testing](../../docs/engineering/architecture-testing.md)) must pass, with each new
service registered, before the slice can exit.
