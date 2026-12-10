# S26 — cashier

**Design only** | Finance | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S26; functional mapping [D28](../../docs/domains/d28.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own deposit/withdrawal intents, methods, fees and external payment business state.

## Architecture profile
**Rich DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: workflow, saga with Transactions. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
DepositRequest; WithdrawalRequest; PaymentMethodRef; FeePolicySnapshot; CashierCase; ExternalFundsRequest.

Private logical DB: `db_cashier`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: CreateDeposit; ConfirmPaymentEvidence; RequestWithdrawal; CalculateFee; CancelWithdrawal; HandleChargeback.

Published events: DepositPending; DepositConfirmed; WithdrawalRequested; WithdrawalCompleted; WithdrawalFailed; FeeAssessed.

Collaborators: payment-adapter; compliance; responsible-gaming; player-account; transactions; wallet; ledger. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Verified PSP evidence, visible versioned fee, reserve before payout, no credit from browser redirect.

Duplicate/late callbacks and chargebacks use auditable state/reversal; ambiguity is not success.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
