# F2B — synthetic wager and settlement
Status: proposed; owner approval required. Dependency: 003 + 004.

## Scope and authorities
S15–S19, S22, S28–S29, S33; ADR-002–007/010/017.

## Functional requirements
Versioned rule pack for approved straight and independently priced parlay; provisional quote, explicit acceptance, risk and limit guards, durable funds/exposure/RG receipts, official result, settlement and correction; observable pending recovery.

## Non-goals
No correlated parlay, cashout, if bets, buy points or other unapproved product; no real money.

## Acceptance criteria
Expired quote cannot accept; duplicate/timeout recovers same intent; no acceptance without receipts; concurrent limits cannot overcommit; official result replay no duplicate payout; correction linked and reconciled.

## Governance
Constitution, service cards, approved ADRs and applicable source references govern. No invented endpoints, house rules, performance claims or production approval. See [plan](plan.md) and [tasks](tasks.md).
