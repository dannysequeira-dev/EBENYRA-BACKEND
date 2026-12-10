# F4 — advanced product and commercial scale
Status: proposed; owner approval required. Dependency: 005 + applicable 006.

## Scope and authorities
S15/S19/S21/S23 extensions; ADR-004/007/008/012.

## Functional requirements
Versioned specs for open parlay, if bets, teasers, Asian handicap, props, derivatives, buy points, correlated products, cashout, related/family/circle games, boosts, follow books and commercial tables; B2B tenant isolation and scoped distribution.

## Non-goals
No advanced product enabled without independently approved rule pack; no speculative microservice deployment.

## Acceptance criteria
Each product has explicit eligibility, payoff, void/push/correction and exposure tests; cashout/settlement exclusive; B2B isolation, version support and rollback proven.

## Governance
Constitution, service cards, approved ADRs and applicable source references govern. No invented endpoints, house rules, performance claims or production approval. See [plan](plan.md) and [tasks](tasks.md).

## Architecture profile

Every service in this slice follows [ADR-018](../../docs/adr/ADR-018-architecture-patterns.md) and
the profile on its service card. The ArchUnit gate
([architecture testing](../../docs/engineering/architecture-testing.md)) must pass, with each new
service registered, before the slice can exit.
