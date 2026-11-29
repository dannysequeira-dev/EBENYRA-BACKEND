# S27 — payment-adapter

**Design only** | Finance | P0/P1

Source: Backend Architecture and Microservices v0.1 (03), §5, S27; functional mapping [D28](../../docs/domains/d28.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own PSP connector mapping, external references and callback receipts.

## Architecture profile
**Hexagonal / Functional Core / Adapters** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: DTO, HTTP and webhook adapters, anti-corruption layer, cryptographic validation. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
PSPConnection; ExternalPaymentRef; CallbackReceipt; ProviderTokenRef; RetryCursor; ProviderMapping.

Private logical DB: `db_payment_adapter`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: InitiateProviderPayment; QueryProviderPayment; RequestProviderPayout; VerifyCallback; ReplayProviderCallback.

Published events: ProviderPaymentSucceeded; ProviderPaymentFailed; ProviderWithdrawalSucceeded; ProviderChargebackReceived.

Collaborators: cashier. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Authenticity, anti-replay, dedupe and actual provider status; HTTP 200 is not financial confirmation.

Unknown stays INDETERMINATE; reconcile before capture/release.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
