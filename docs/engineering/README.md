# Engineering standards

English only. One spec per scoped vertical slice. Identify S/D IDs, invariants, acceptance, non-goals and open decisions. Evaluate Rust, Java, Go, C# and other justified options; choose SQL/NoSQL and messaging per service after evidence. AWS/Azure/hybrid remain open; ClickHouse, DuckDB and OpenSearch are not preferred service databases. No stack decision yet.

Define versioned contracts, precision, IDs, UTC, tenant/book scopes, errors and security. CI design: formatting, lint, build, unit, property, contract, integration, secret/dependency scanning, SBOM, migration/restore and E2E gates as applicable. No application CI yet. Pin dependencies and measure performance with reproducible workloads.

Critical test cases: concurrent wallet spend, exposure and RG; crash after every saga step; timeout after commit; duplicate or altered payload; stale/reordered event; TTL/fencing; replay; settlement reversal; cashout race; OIDC linking; tenant isolation; restoration and reconciliation. Require independent math/security review for critical changes.

Grafana global, per-service and appropriately scoped book dashboards from F0. Track latency, lag, errors, holds, pending/recovering operations, source freshness, reconciliation drift, journal failures, identity failures and callbacks. Logs structured/redacted, trace and correlation IDs. SLOs, retention and alert thresholds require ADR. No fabricated test results.

## Local quality and self-hosted delivery
Owner decision 2026-11-28: no GitHub Actions, including self-hosted runners, and no hosted CI/CD. GitHub is source control/PR review only. Mandatory local Docker checks before commit, push, PR, merge and pull. Install repo hooks with scripts/install-hooks.sh; use scripts/pull-checked.sh because Git has no native pre-pull hook. Future pipeline controller and executors must be self-hosted on EBENYRA infrastructure, to be selected later. See docs/engineering/local-quality.md.
