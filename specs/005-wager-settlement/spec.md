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

## Mandatory backoffice ticker
S17/S32/S33 expose scoped snapshot and WebSocket updates for incoming/delayed, pending, accepted, rejected, recovery and settled wagers; separate transaction events originate with S25 and are linked by operation/ticket references. A ticker projection never authorizes a wager. Staff review uses versioned authoritative commands, reason, audit, and maker-checker where policy requires. See [gateway/realtime](../../docs/delivery/gateway-realtime.md).
