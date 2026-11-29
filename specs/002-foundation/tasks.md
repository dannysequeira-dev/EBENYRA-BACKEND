# F0 — governance and platform foundation — task checklist
Status: not exited. Only the substrate the financial kernel needs exists. Evidence: [implementation progress](../../docs/delivery/implementation-progress.md).

- [ ] 002-foundation-00 Confirm scope, dependencies and required ADR acceptance.
- [ ] 002-foundation-01 Approve tenant and identity trust model.
- [ ] 002-foundation-02 Create approved workspace and per-service DB migrations/credentials. _Partial: workspace done; databases exist for S24, S25, S28 only._
- [ ] 002-foundation-03 Implement S01/S02 identity, scopes and token validation.
- [ ] 002-foundation-04 Implement S03–S05 protection interfaces and deny defaults.
- [ ] 002-foundation-05 Implement S06/S07 manual catalog and event versioning.
- [ ] 002-foundation-06 Add S31/S32 audit and operational health.
- [ ] 002-foundation-07 Add CI, dashboards, integration/security/restore tests. _Partial: local gates (no hosted CI by owner decision), dashboards and a restore drill for the existing databases._
- [ ] 002-foundation-90 Independent review, evidence and rollback verification.
- [ ] 002-foundation-99 Owner approval of slice exit; update roadmap and linked contracts.

## Mandatory additions (before F0 exit)
- [ ] F0-G01 Approve gateway routing, service identity, integration credential and human session threat model.
- [ ] F0-G02 Deliver API Gateway and WebSocket gateway with scoped subscriptions and synthetic snapshot/reconnect tests.
- [ ] F0-G03 Deliver player administration contracts, scoped roles and audit; verify direct unauthorized requests fail.
- [ ] F0-G04 Define machine authentication and credential lifecycle with S02/S30; test tenant/audience separation.
