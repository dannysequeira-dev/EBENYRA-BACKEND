# Service catalog

Source 03 §4.1, §5 and §6. These 35 logical service cards define the design catalog. See
[implementation progress](../docs/delivery/implementation-progress.md) for actual synthetic-only
materialization and [ADR-020](../docs/adr/ADR-020-recovery-control-plane.md) for the technical
Recovery Control deployable. All persistent services must own a private DB; commands/events in
cards are semantic proposals unless accepted contracts or implementation evidence say otherwise.

[ADR-018](../docs/adr/ADR-018-architecture-patterns.md) and ADR-020 assign profiles. The
[machine-readable registry](../docs/architecture/service-profiles.json) mirrors those assignments.
[ADR-026](../docs/adr/ADR-026-modular-service-architecture.md) requires a modular layout for Rich DDD
only; the [migration handoff](../docs/delivery/architecture-migration.md) records the baseline and
next work. Runtime selection remains governed by ADR-013; the registry and
[ADR-027](../docs/adr/ADR-027-service-persistence-strategy.md) govern JDBC/ORM-first persistence.

| ID | Service | Group | Domains | Scope | Private logical DB |
|---|---|---|---|---|---|
| S01 | [tenancy-policy](tenancy-policy/README.md) | Governance and identity | D01,D05 | P0 | db_tenancy_policy |
| S02 | [identity](identity/README.md) | Governance and identity | D02 | P0 | db_identity |
| S03 | [player-account](player-account/README.md) | Governance and identity | D03 | P0 | db_player_account |
| S04 | [compliance](compliance/README.md) | Governance and identity | D04 | P0 | db_compliance |
| S05 | [responsible-gaming](responsible-gaming/README.md) | Governance and identity | D04 | P0 | db_responsible_gaming |
| S06 | [sports-catalog](sports-catalog/README.md) | Sports data | D06 | P0 | db_sports_catalog |
| S07 | [event-lifecycle](event-lifecycle/README.md) | Sports data | D07,D10 | P0 | db_event_lifecycle |
| S08 | [sports-feed-adapter](sports-feed-adapter/README.md) | Sports data | D08 | P1 | db_sports_feed_adapter |
| S09 | [official-results](official-results/README.md) | Sports data | D09 | P0 | db_official_results |
| S10 | [market-catalog](market-catalog/README.md) | Markets and pricing | D11 | P0 | db_market_catalog |
| S11 | [probability-model](probability-model/README.md) | Markets and pricing | D12 | P0 | db_probability_model |
| S12 | [pricing-engine](pricing-engine/README.md) | Markets and pricing | D13 | P0 | db_pricing_engine |
| S13 | [trading-operations](trading-operations/README.md) | Markets and pricing | D14,D15 | P0/P1 | db_trading_operations |
| S14 | [market-publication](market-publication/README.md) | Markets and pricing | D16 | P0 | db_market_publication |
| S15 | [bet-product-rules](bet-product-rules/README.md) | Wagers and risk | D17 | P0 | db_bet_product_rules |
| S16 | [bet-quote](bet-quote/README.md) | Wagers and risk | D18 | P0 | db_bet_quote |
| S17 | [wager-order](wager-order/README.md) | Wagers and risk | D19 | P0 | db_wager_order |
| S18 | [operational-limits](operational-limits/README.md) | Wagers and risk | D20 | P0 | db_operational_limits |
| S19 | [exposure-risk](exposure-risk/README.md) | Wagers and risk | D21 | P0 | db_exposure_risk |
| S20 | [player-trading-risk](player-trading-risk/README.md) | Wagers and risk | D22 | P1 | db_player_trading_risk |
| S21 | [promotions](promotions/README.md) | Wagers and risk | D23 | P1 | db_promotions |
| S22 | [settlement](settlement/README.md) | Wagers and risk | D24 | P0 | db_settlement |
| S23 | [cashout](cashout/README.md) | Wagers and risk | D25 | P2 | db_cashout |
| S24 | [wallet](wallet/README.md) | Finance | D26 | P0 | db_wallet |
| S25 | [transactions](transactions/README.md) | Finance | D27 | P0 | db_transactions |
| S26 | [cashier](cashier/README.md) | Finance | D28 | P0 | db_cashier |
| S27 | [payment-adapter](payment-adapter/README.md) | Finance | D28 | P0/P1 | db_payment_adapter |
| S28 | [ledger](ledger/README.md) | Finance | D29 | P0 | db_ledger |
| S29 | [reconciliation](reconciliation/README.md) | Finance | D30 | P0 | db_reconciliation |
| S30 | [casino-adapter](casino-adapter/README.md) | Finance | D31 | P1 | db_casino_adapter |
| S31 | [integrity](integrity/README.md) | Operations and read models | D32 | P0 | db_integrity |
| S32 | [operations](operations/README.md) | Operations and read models | D33 | P0 | db_operations |
| S33 | [reporting](reporting/README.md) | Operations and read models | D34 | P0/P1 | db_reporting |
| S34 | [communications](communications/README.md) | Operations and read models | D35 | P0/P1 | db_communications |
| S35 | [experience-query](experience-query/README.md) | Operations and read models | D06,D07,D11,D16,D19,D26 (projection only) | P0 | db_experience_query |

## Outside the business catalog

A technical deployable that is no business capability has no S number and no domain card.

| Deployable | Purpose | Decision | Private logical DB |
|---|---|---|---|
| [recovery-control](recovery-control/README.md) | Recovery epochs, checkpoints, authority trust and approvals. Skeleton and trust registry only | [ADR-020](../docs/adr/ADR-020-recovery-control-plane.md) | db_recovery_control, separate cluster |
