# ADR proposals of Spec 012

Every file here is the draft as reviewed. The [owner mandate](../owner-mandate.md) accepted them; the accepted texts are
in `docs/adr`, which holds where they differ. After approval each text moves there in the first documentation task (T101).

| Draft | Relation to the register | Decision |
| --- | --- | --- |
| [ADR-001](ADR-001-identity-realms-and-privacy.md) | Answers an open ADR | D012-2 |
| [ADR-008, part](ADR-008-tenant-isolation.md) | Answers an open ADR for the identity services | D012-9 |
| [ADR-010, part](ADR-010-authorization-freshness.md) | Identity freshness only; the rest stays open | D012-7 |
| [ADR-011, part](ADR-011-identity-data-retention.md) | Classification of identity data only | D012-8 |
| [ADR-029](ADR-029-authentication-technology.md) | New | D012-3, D012-21 |
| [ADR-030](ADR-030-sessions-and-delegated-context.md) | New | D012-4 |
| [ADR-031](ADR-031-workload-and-integration-trust.md) | New | D012-5 |
| [ADR-032](ADR-032-identity-recovery.md) | New; beside ADR-020 to ADR-025, not over them | D012-6, D012-14 |

**Approval may name a part.** A checkpoint needs only the parts listed in the [plan](../plan.md#what-c1-needs). Approving a part approves nothing else in the same file; for example the epoch of S01 in ADR-032 says nothing about the bootstrap.

ADR-005 (jurisdiction policies) stays open. S01 is built to hold such policies and none is proposed.
