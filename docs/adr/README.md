# ADR register — all decisions below remain open

Sources: 03 §14 and proposed engineering additions. Resolve affected decisions before implementation.

| ID | Decision |
|---|---|
| ADR-001 | Multi-book identity sharing and privacy |
| ADR-002 | Separate Wallet/Ledger DB recovery, Wager/Transactions/Exposure/RG coordination, fencing and compensation |
| ADR-003 | Official source authority per sport/book, including manual |
| ADR-004 | Initial bet types and portable payoff |
| ADR-005 | Jurisdictions, hard caps and approval |
| ADR-006 | Currency, conversion, minor units and rounding |
| ADR-007 | Resettlement reversal after withdrawal |
| ADR-008 | Tenant isolation and B2B hosting/distribution |
| ADR-009 | Provider adapter instance boundaries |
| ADR-010 | SLO, lag, freshness and acceptance thresholds |
| ADR-011 | Privacy, retention and pseudonymization |
| ADR-012 | B2B versioning, licensing and support |
| ADR-013 | Proposed: languages, runtimes, frameworks |
| ADR-014 | Proposed: private database engines and isolation |
| ADR-015 | Proposed: broker, transport and contracts |
| ADR-016 | Proposed: cloud, observability and CI/CD |
| ADR-017 | Proposed: chart of accounts, exact monetary precision and accounting rules |

ADR format: status, date, owner, context, affected S/D IDs, options, evidence, decision, consequences, risks, rollback, approval. Source 02 §8.3 vs 03 §4.2 conflict is recorded in ADR-002 scope. No ADR is implicitly approved by its existence.

## Owner approval and tooling

See [recorded approval](../delivery/owner-approval.md) and [Docker platform](../engineering/container-platform.md). Approved baseline and permission to start are recorded; remaining technical evidence and unspecified decisions are not deemed resolved.
