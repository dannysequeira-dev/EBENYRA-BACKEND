# Backend implementation blueprint
Status: proposed for owner review; no runtime or ADR approval implied. Baseline: Phase 000 and the 35 logical service cards.

Start with [Phase 001](../../specs/001-technology/spec.md), [technology decision proposal](technology.md), and [integration contract](integration-contract.md). Read the constitution and existing roadmap before execution. Each slice below includes spec, plan and tasks. Execute only after explicit approval of the relevant spec/plan and ADRs; tasks are not completed.

| Slice | Spec | Dependency | Evidence gate |
|---|---|---|---|
| F0 | [002-foundation](../../specs/002-foundation/spec.md) | 001 | isolated persistence, identity, policy, telemetry |
| F1 | [003-manual-markets](../../specs/003-manual-markets/spec.md) | F0 | publish and suspend manual markets |
| F2A | [004-financial-kernel](../../specs/004-financial-kernel/spec.md) | F0 | financial reconciliation and crash recovery |
| F2B | [005-wager-settlement](../../specs/005-wager-settlement/spec.md) | F1 + F2A | synthetic end-to-end wager and settlement |
| F3 | [006-integrations](../../specs/006-integrations/spec.md) | F2B | independently verified provider adapters |
| F4 | [007-advanced-commercial](../../specs/007-advanced-commercial/spec.md) | F2B, relevant F3 | certified product rule packs and B2B isolation |

F1 and F2A may proceed in parallel once F0 contracts stabilize. Prioritize one demonstrable synthetic vertical slice before breadth. No real money until [release gates](release-gates.md). F3/F4 are planning-level and require provider/product-specific child specs. No commercial deadline is asserted. Frontend has separate specs; coordinate via versioned contracts, not cross-repository changes.

## Mandatory launch scope — owner clarification
The owner explicitly requires Cashier, human and integration authentication, API Gateway, WebSocket live updates, casino/integration provisioning and wallet protocol, Player Management, Wager Ticker and Transaction Ticker. These are not optional post-launch features. Read [mandatory launch requirements](mandatory-launch.md), [integration authentication and wallet protocol](casino-integration.md), and [gateway and realtime](gateway-realtime.md). This clarification supersedes earlier proposed scope/timing where inconsistent; it does not approve implementation, house rules, providers or real-money release. Phase 002 delivers gateway/auth/WebSocket foundations; Phase 003 starts trading/player management and live read updates; Phase 004 delivers Cashier, reservation protocol and transaction ticker; Phase 005 completes incoming wager ticker and settlement; Phase 006 must deliver a functioning synthetic casino integration before launch, not merely a roadmap. Actual vendor and jurisdiction gates remain required.

## Owner approval and tooling

See [recorded approval](owner-approval.md) and [Docker platform](../engineering/container-platform.md). Approved baseline and permission to start are recorded; remaining technical evidence and unspecified decisions are not deemed resolved.

## Local quality and self-hosted delivery
Owner decision 2026-11-28: no GitHub Actions, including self-hosted runners, and no hosted CI/CD. GitHub is source control/PR review only. Mandatory local Docker checks before commit, push, PR, merge and pull. Install repo hooks with scripts/install-hooks.sh; publish with scripts/push-checked.sh (it runs both gates first unless valid evidence for that exact commit exists; pre-push only verifies that evidence); use scripts/pull-checked.sh because Git has no native pre-pull hook. Future pipeline controller and executors must be self-hosted on EBENYRA infrastructure, to be selected later. See docs/engineering/local-quality.md.
