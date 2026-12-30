# S03 — player-account

**Design only** | Governance and identity | P0

Source: Backend Architecture and Microservices v0.1 (03), §5, S03; functional mapping [D03](../../docs/domains/d03.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own player business profile and the account of a player in a book; compose operational eligibility. The account is
the membership: there is no separate membership record (Spec 012, not yet implemented).

## Architecture profile
**Moderate DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: outbox. Other implementation choices require an approved specification and ADR.

## Owned conceptual model
Player; PlayerAccount; ProfileRecord; Preferences; PlayerStatusHistory; ContactVerificationRef.

Private logical DB: `db_player_account`. Own credentials, migrations, backup, restore and retention; no foreign service SQL. Physical schemas and storage engine remain unselected.

## Semantic contracts
Commands/queries: OpenPlayerAccount; UpdatePreferences; LockAccount; ClosePlayerAccount; GetPlayerEligibilitySnapshot.

Published events (names of Spec 012, not yet published): PlayerAccountOpened; PlayerAccountSuspended;
PlayerAccountReleased; PlayerAccountRestricted; PlayerAccountClosed; PlayerAccountReopened; ProfileUpdated;
ProtectiveCaseOpened; ProtectiveCaseEnded.

Collaborators: identity; compliance; responsible-gaming; integrity; wallet. These are contractual relationships, not direct database links or a finalized dependency graph.

## Invariants and recovery
An account is explicit per book; closed accounts retain history; an account or VIP does not imply eligibility.

Unknown or expired mandatory KYC/RG blocks new wagers.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
