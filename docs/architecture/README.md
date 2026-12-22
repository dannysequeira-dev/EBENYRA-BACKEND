# Architecture

Sources: 03 §§1–6; 02 §§2–4. The target consists of six operational groups and 35 candidate persistent services; see [service catalog](../../services/README.md) and [domain mapping](../domains/README.md). An edge/API layer is stateless infrastructure unless it becomes a business data owner. Every materialized service has its own logical DB and credentials.

Manual entry and optional provider observations converge on canonical sports catalog, event lifecycle and official results. Market Catalog owns market identity, Pricing owns prices, Publication owns current availability, Quote is provisional, Wager owns tickets, Risk owns exposure and Settlement interprets confirmed results. Transactions coordinates Wallet and Ledger; Cashier owns external payment lifecycle. Experience Query is eventual and never authorizes acceptance.

Use rich DDD only for meaningful invariants, functional math kernels for deterministic computation, DTO/ACL adapters, CQRS for useful projections, persisted sagas for distributed coordination and outbox/inbox for durable events. No universal event sourcing. Use [critical flows](flows-and-contracts.md) and [ADRs](../adr/README.md) to refine contracts. The stack is decided in ADR-013 to ADR-016. [ADR-018](../adr/ADR-018-architecture-patterns.md) assigns the architecture profile of every service and gateway.


[ADR-026](../adr/ADR-026-modular-service-architecture.md) defines the language-neutral physical
module layout for Rich DDD, without changing ADR-018 profiles or the ADR-013 approved Java runtime.
See the [service profile registry](service-profiles.json), the
[modular service standard](../engineering/modular-service-architecture.md) and the
[migration handoff](../delivery/architecture-migration.md). The layout is implemented for Wallet, Ledger and
Transactions on the spec 008 branch (pending owner review and merge); no other Rich service is materialized yet.
[ADR-027](../adr/ADR-027-service-persistence-strategy.md) governs the per-service JDBC/ORM policy;
ORM implementation remains pending.
