# Critical flows and contracts

Sources: 03 §§7–10, 02 §§7–10. Semantic designs, not finalized API schemas.

## Placement
Wager persists order, idempotency key and payload hash; validate eligibility, rules, current market and versions; reserve RG, exposure, promotion if applicable and money through Transactions. Revalidate after delay. Persist commit preparation; capture money and balanced journal, confirm exposure and RG; publish ACCEPTED only after durable receipts. On timeout or crash, query operation IDs, recover or compensate; reverse orphan captures. ADR-002 must define exact commit decision, fencing, leases, lock order and crash behavior.

## Settlement
Results confirms official version; Settlement applies immutable ticket and shared payoff rule; issue versioned payout instruction to Transactions. Ledger posts and Wallet reflects confirmed movement. Mark paid only with durable receipt; release exposure. Corrections create new settlement versions and linked reversal/replacement. Cashout requires exclusive ticket version against ordinary settlement.

## Cashier and casino
Cashier validates intent, policy and fee snapshot. Verified PSP callback is deduplicated; net credit and fee are separately accounted. Withdrawal reserves before provider call; confirmed success captures, confirmed failure releases; ambiguous outcome stays UNKNOWN pending inquiry. Casino maps round/operation references through Transactions; no adapter writes Wallet or Ledger directly.

## Manual-first
Provision book and policy, manually register sport, participants, fixture and market; validate price and publish; quote, accept synthetic funds, confirm result, settle and reconcile. Stale optional feed suspends only dependent markets. Source provenance, ordering, freshness and approval are explicit.

## Contract envelope
eventId, eventType, schemaVersion, aggregateType, aggregateId, aggregateVersion, tenantId, bookId when scoped, jurisdictionRef, occurredAt and recordedAt UTC, correlationId, causationId, traceId, producer, actor/classification, idempotency key reference and payload hash as applicable. No unnecessary PII. Synchronous hard guards need deadlines and status lookup on timeout. Durable producer outbox; consumer inbox, dedupe, checkpoint and replay. At-least-once delivery is not exactly-once transport; economic effects must be idempotent. Distinguish DENIED, REQUOTE_REQUIRED, PENDING/UNKNOWN, CONFLICT, SUSPENDED and UNAVAILABLE. Unknown is never success.
