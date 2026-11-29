# EBENYRA Constitution v1.1

Status: owner-approved Phase 000 documentation direction; individual design decisions and implementation plans still require approval.

## I. Product sovereignty
The core MUST operate manually without external feeds. Adapters propose observations; canonical owners decide. No dependency on another sportsbook engine. Commercial distribution and own operation share the same configurable core.

## II. Ownership and isolation
One writer per fact. Each materialized persistent service MUST own an exclusive database, credentials, migrations, backups, and restore procedure. No cross-service SQL, foreign keys, shared schema or direct writes. Tenant, book, brand and capital pool are distinct. No speculative deployment of 35 processes.

## III. Financial integrity
Wallet owns spendability; Ledger owns append-only balanced journals; Transactions owns monetary intent; Cashier owns external payment lifecycle. Use exact decimals or integer minor units with explicit currency, scale and rounding. No binary floating point for money. No double economic effect, unjournaled permanent movement or negative ordinary spendability. Corrections use linked reversal/replacement. Never claim distributed ACID.

## IV. Acceptance and settlement
Quotes expire; accepted odds, lines, stake, policy, payout rule and jurisdiction snapshots are immutable. ACCEPTED requires durable receipts for funds, journal, exposure and protective consumption. Unknown outcomes recover or compensate. Risk and Settlement share the same approved versioned payoff semantics. Official confirmed result versions only. Cashout and settlement must not pay twice.

## V. Player protection and legal readiness
Fail closed for unavailable mandatory eligibility, age/KYC, responsible gaming, money, risk and market authority. Optional feed failure affects only dependent markets. No commercial override of protective or legal restrictions. No real money until applicable licensing, security, certification, independent review and operating controls are verified. Never design deceptive targeting or control bypasses.

## VI. Distributed contracts
Use synchronous authoritative guards for hard decisions and durable events for facts. Local outbox/inbox, idempotency plus payload hash, correlation, fencing, deadlines, recovery, replay and compatible schema evolution. DDD/hexagonal where justified; CQRS for useful projections; no blanket event sourcing.

## VII. Quality and operability
Grafana global and per-service from F0; structured redacted logs, metrics, traces, health, alerting, reconciliation and recovery. Least privilege, tenant isolation, maker-checker and secret hygiene. Require property, contract, integration, concurrency and failure-injection tests for applicable critical flows. Report evidence rather than assumed success.

## VIII. Governance and English
Specification → plan → ADRs → approved tasks → implementation → independent review. No implementation until explicit approval of the scoped spec and plan. English ONLY for repository artifacts, technical reports, naming, comments, and agent output. Record conflicts and unknowns; never invent house rules. Constitutional amendments require version, rationale, impact, migration and owner approval. Law and safety obligations remain mandatory.

## IX. Self-hosted delivery


## Local quality and self-hosted delivery
Owner decision 2026-11-28: no GitHub Actions, including self-hosted runners, and no hosted CI/CD. GitHub is source control/PR review only. Mandatory local Docker checks before commit, push, PR, merge and pull. Install repo hooks with scripts/install-hooks.sh; use scripts/pull-checked.sh because Git has no native pre-pull hook. Future pipeline controller and executors must be self-hosted on EBENYRA infrastructure, to be selected later. See docs/engineering/local-quality.md.
