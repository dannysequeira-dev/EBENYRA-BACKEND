# F1 — manual event and market vertical slice
Status: proposed; owner approval required. Dependency: 002.

## Scope and authorities
S09–S14, S35; ADR-003/004/010/015.

## Functional requirements
Official result source configuration; explicit market identity, line type, selections and versions; manual prices; approved publication and suspension; eventual browse projection with freshness. Manual workflow works without feeds.

## Non-goals
No derived markets or live automated price changes unless separately approved; no placement.

## Acceptance criteria
Fixture and market publish via authorized operator; stale updates rejected; projection catches up; suspended market unavailable for quote; source provenance auditable.

## Governance
Constitution, service cards, approved ADRs and applicable source references govern. No invented endpoints, house rules, performance claims or production approval. See [plan](plan.md) and [tasks](tasks.md).

## Architecture profile

Every service in this slice follows [ADR-018](../../docs/adr/ADR-018-architecture-patterns.md) and
the profile on its service card. The ArchUnit gate
([architecture testing](../../docs/engineering/architecture-testing.md)) must pass, with each new
service registered, before the slice can exit.
