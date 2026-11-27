# Bounded context catalog

Source 02 §4–5 and source 03 §6. Bounded contexts are business ownership, not necessarily deployments. S35 is a cross-domain read projection, not a domain owner. Scope P0/P1/P2 follows the blueprint; the later service architecture can split scope differently.

| ID | Context | Scope | Service owner(s) |
|---|---|---|---|
| D01 | [Operators, books, brands and jurisdictions](d01.md) | P0 | S01 |
| D02 | [Identity, authentication and authorization](d02.md) | P0 | S02 |
| D03 | [Player account and operational eligibility](d03.md) | P0 | S03 |
| D04 | [Compliance, KYC/AML and responsible gaming](d04.md) | P0 | S04,S05 |
| D05 | [Business policies, configuration and versions](d05.md) | P0 | S01 |
| D06 | [Sports taxonomy and participants](d06.md) | P0 | S06 |
| D07 | [Events, fixtures and calendar](d07.md) | P0 | S07 |
| D08 | [External adapters and feed ingestion](d08.md) | P1 | S08 |
| D09 | [Official results, statistics and evidence](d09.md) | P0 | S09 |
| D10 | [Event relationships, families and correlation](d10.md) | P0 | S07 |
| D11 | [Market types, markets and selections](d11.md) | P0 | S10 |
| D12 | [Probability models and calibration](d12.md) | P0 | S11 |
| D13 | [Pricing and derivatives engine](d13.md) | P0 | S12 |
| D14 | [Trading and odds management](d14.md) | P0 | S13 |
| D15 | [Line profiles, inheritance and personalized prices](d15.md) | P1 | S13 |
| D16 | [Market availability, in-play and distribution](d16.md) | P0 | S14 |
| D17 | [Bet types and payout rules](d17.md) | P0 | S15 |
| D18 | [Quotes, betslip and prevalidation](d18.md) | P0 | S16 |
| D19 | [Bet orders, acceptance and ticket lifecycle](d19.md) | P0 | S17 |
| D20 | [Operational limit configuration](d20.md) | P0 | S18 |
| D21 | [Risk engine, liability and exposure reservation](d21.md) | P0 | S19 |
| D22 | [Commercial player profile and trading risk](d22.md) | P1 | S20 |
| D23 | [Promotions, incentives and odds boosts](d23.md) | P1 | S21 |
| D24 | [Settlement, payout and resettlement](d24.md) | P0 | S22 |
| D25 | [Cashout and early close](d25.md) | P2 | S23 |
| D26 | [Wallet balances and reservations](d26.md) | P0 | S24 |
| D27 | [Transactions, multi-product money orchestration](d27.md) | P0 | S25 |
| D28 | [Cashier deposits, withdrawals and fees](d28.md) | P0 | S26,S27 |
| D29 | [Ledger and double-entry accounting](d29.md) | P0 | S28 |
| D30 | [Financial reconciliation, PSP settlement and treasury](d30.md) | P0 | S29 |
| D31 | [Casino gateway and round adaptation](d31.md) | P1 | S30 |
| D32 | [Integrity, fraud prevention and investigation](d32.md) | P0 | S31 |
| D33 | [Operational backoffice, approvals and audit](d33.md) | P0 | S32 |
| D34 | [Reporting, metrics and regulatory evidence](d34.md) | P0 | S33 |
| D35 | [Transactional notifications and communications](d35.md) | P1 | S34 |
