# Mandatory launch requirements
Status: owner-required scope clarified 2026-11-28; technical proposals require scoped approval. These requirements complement existing constitution and service catalog.

| Requirement | Authority | Delivery gate |
|---|---|---|
| Human auth, local/Google OIDC, staff MFA, session revocation | S02/S01 | F0 |
| Integration authentication, separate credentials per integration | S02/S30 | F0 design, F3 synthetic operation |
| API Gateway and authenticated WebSocket Gateway | stateless infrastructure, S02/S01 authorization | F0 foundation |
| Player Management | S03 business profile, S02 identity, S04/S05 protection, S18 limits, S32 audit | F0/F1 |
| Cashier | S26, S27, S25/S24/S28/S29 | F2A |
| Transaction Ticker | S25/S26/S30 facts, S33 projection, S32 operational actions | F2A |
| Incoming Wager Ticker | S17/S19/S22 facts, S33 projection, S32 authorized cases | F2B |
| Casino integration registry, iframe launch, wallet reserve/finalize | S30, S02, S25/S24/S28 | F3; mandatory launch |

## Player management
Staff can search/filter by scoped player ID, book, status and approved profile fields; create/invite player, inspect identity/membership, update authorized contact/profile data, lock/unlock under policy, revoke sessions, view balance/holds, wagers/transactions, manage permitted limits and protection cases through owning services. Never display password or allow arbitrary balance edits, bypass self-exclusion or expose unrelated tenant data. Password reset through S02 verified recovery, not staff reading credentials. Require role/scope, reason, version checks, audit and maker-checker for sensitive changes. Master/agent hierarchy and limits must be explicitly scoped and approved, not inferred from player ID. Test cross-tenant, privilege escalation, concurrent updates, expired sessions and protection denial.

## Cashier
Player and staff views cover available/reserved balances from S24, deposit/withdrawal methods, amounts/currency, transparent fees, intent status, history and reconciliation references. S26 owns business intent; S27 verifies external callbacks; S25 coordinates ledger/wallet. A withdrawal reserves before provider payout; success captures, confirmed failure releases, ambiguous status remains pending/unknown. Staff review and reversals use audited commands, never direct wallet writes. Synthetic provider mandatory for sandbox; real PSP requires contracts, verification and independent sign-off.

## Delivery rule
A launch candidate is incomplete until all mandatory requirements pass integration, authorization, concurrency, recovery and independent review gates. Sandbox first, real-money gates unchanged. See [casino integration](casino-integration.md), [gateway/realtime](gateway-realtime.md), [release gates](release-gates.md).
