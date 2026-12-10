# S30 — casino-adapter

**Design only** | Finance | P1

Source: Backend Architecture and Microservices v0.1 (03), §5, S30; functional mapping [D31](../../docs/domains/d31.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own provider session/round mapping and normalized bet/win/rollback requests.

## Architecture profile
**Hexagonal / Functional Core / Adapters** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: anti-corruption layer, DTO mapping, idempotency. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
CasinoProvider; CasinoSessionRef; CasinoRound; ProviderTransactionMap; CallbackReceipt; RollbackChain.

Private logical DB: `db_casino_adapter`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: OpenCasinoSession; AcceptBetCallback; AcceptWinCallback; AcceptRollback; GetRoundState.

Published events: CasinoBetRequested; CasinoWinRequested; CasinoRollbackRequested; CasinoRoundClosed.

Collaborators: identity; player-account; transactions. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
Unique provider/round/kind/external transaction; rollback references original; no hidden wallet.

Return recorded outcome on retry; ask Transactions if unknown.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
