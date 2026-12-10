# F0 — governance and platform foundation
Status: proposed; owner approval required. Dependency: 001.

## Scope and authorities
S01–S07, S31–S32, S34 as needed; ADR-001/005/008/010/011/013–016.

## Functional requirements
Tenant/book/brand/capital-pool distinction; Google OIDC and policy-controlled local identity; staff/player audiences; player profile, KYC/RG state, manual sports catalog and event lifecycle; audit and health.

## Non-goals
No real money, provider or wager acceptance. Synthetic users only.

## Acceptance criteria
Cross-tenant access denied; OIDC linking and recovery tests; unavailable eligibility fails closed; each DB restore; correlated Grafana telemetry.

## Governance
Constitution, service cards, approved ADRs and applicable source references govern. No invented endpoints, house rules, performance claims or production approval. See [plan](plan.md) and [tasks](tasks.md).

## Mandatory owner scope
Implement S02 human and machine authentication (separate audiences), trusted tenant/book resolution, API Gateway for player/staff/integration access, and WebSocket gateway with authenticated subscriptions and gap recovery. S03 must support scoped player management and S32 audited backoffice commands. See [gateway/realtime](../../docs/delivery/gateway-realtime.md) and [launch scope](../../docs/delivery/mandatory-launch.md).

## Architecture profile

Every service in this slice follows [ADR-018](../../docs/adr/ADR-018-architecture-patterns.md) and
the profile on its service card. The ArchUnit gate
([architecture testing](../../docs/engineering/architecture-testing.md)) must pass, with each new
service registered, before the slice can exit.
