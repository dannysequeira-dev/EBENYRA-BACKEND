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
