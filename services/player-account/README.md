# S03 — player-account

**Synthetic sandbox (Spec 012 C4)** | Governance and identity | P0

Operation: [runbook](../../docs/operations/player-account.md). Contract:
[OpenAPI](../../contracts/players/player-account.v1.openapi.json). Evidence: `specs/012-identity-access-tenancy/evidence/c4.md`.

Source: Backend Architecture and Microservices v0.1 (03), §5, S03; functional mapping [D03](../../docs/domains/d03.md). See [constitution](../../.specify/memory/constitution.md) and [ADR register](../../docs/adr/README.md).

## Authority
Own player business profile and the account of a player in a book; compose operational eligibility. The account is
the membership: there is no separate membership record. It holds no money, limit, KYC result or protection of another
service.

## Architecture profile
**Moderate DDD + Hexagonal** ([ADR-018](../../docs/adr/ADR-018-architecture-patterns.md)). Complementary patterns: outbox. Other implementation choices require an approved specification and ADR.

## Owned model
Player account and its history of states; restrictions and suspensions by class; protective requests and cases;
profile, contact and external references (identifying values sealed); preferences; agent assignment; two-person
changes; security facts.

Private logical DB: `db_player_account`, with own credentials, migrations and backup; no foreign service SQL.
Persistence is ORM-first with explicit JDBC where justified ([ADR-027](../../docs/adr/ADR-027-service-persistence-strategy.md)); row-level security
is a second layer only.

## Semantic contracts
Own account: read, join, preferences, protection, closure. Staff: masked search and read, reveal, profile,
restriction, suspension, cases, and two-person lifting, reopening, closure, agent and recovery release. Workloads:
account lookup, eligibility composition, facts, player security for the import of S02.

Events are written to the outbox of this service and are read at `/facts` and published to no broker: PlayerAccountOpened,
PlayerAccountSuspended, PlayerAccountReleased, PlayerAccountRestricted, PlayerAccountClosed, PlayerAccountReopened,
ProfileUpdated, ProtectiveCaseOpened.

Collaborators: identity (S02) and tenancy-policy (S01). Compliance, responsible-gaming and integrity do not exist, so
no eligibility answer is a permission.

Not built: staff lock and unlock of a player identity (`identity:player.*`).

## Invariants and recovery
An account is explicit per book; closed accounts retain history; an account or VIP does not imply eligibility.

Unknown or expired mandatory KYC/RG blocks new wagers.

## Implementation gates
- Confirm precise contract, applicable source rules and open ADRs; define local consistency and scope.
- Specify authorization, redacted audit, correlation, idempotency where applicable, failure states and telemetry.
- Add service-specific acceptance tests from the mapped domain cards, plus relevant concurrency, replay, recovery and contract tests.
- No production implementation or external integration before scoped approval. No fabricated implementation or test evidence.
