# Roadmap

Phase 000: English documentation, constitution, source traceability, service/domain maps, Claude agents/skills. Phase 001 proposed: technology evaluation, ADR closure and F0 spec. No application implementation without owner approval.

Before functional expansion, complete the scoped
[ADR-026 architecture migration](delivery/architecture-migration.md) and independent review.
This changes internal Rich DDD structure, not delivery order, the ADR-018 profile assignments,
accepted runtime decisions, or financial/production release gates.

| Slice | Objective | Candidate services |
|---|---|---|
| F0 Foundations | Tenancy, Google/local identity, player, KYC/RG, manual catalog, audit, telemetry | S01–S07, S31–S32, S34 as needed |
| F1 Manual market | Manual fixture, markets, pricing, publication and queries | S09–S14, S35 |
| F2 Money and wagers | Money kernel, straight/independent parlay, risk, settlement and reconciliation | S15–S19, S22, S24–S26, S28–S29, S33; S27 if needed |
| F3 Integrations | Feeds, PSP, casino, line profiles, promotions and player risk | S08, S20–S21, S27, S30, S13 extensions |
| F4 Advanced | Cashout, complex products, models and commercial scale | S23 and S15/S19/S21 extensions |

Source 03 §13. P0/P1/P2 designate product scope, not delivery order. Build the financial kernel before placement, validate one synthetic manual flow end-to-end, then expand. Every slice requires accepted spec, tests, independent review, recovery, security and telemetry. Real-money release separately gated by licensing, certification and jurisdiction-specific approval.

## Detailed delivery proposals
See [delivery blueprint](delivery/README.md) for dependency-ordered phase specifications, plans and task checklists. They are proposals, not approved implementation or production authorization.
