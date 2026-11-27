# Engineering standards

English only. One spec per scoped vertical slice. Identify S/D IDs, invariants, acceptance, non-goals and open decisions. Evaluate Rust, Java, Go, C# and other justified options; choose SQL/NoSQL and messaging per service after evidence. AWS/Azure/hybrid remain open; ClickHouse, DuckDB and OpenSearch are not preferred service databases. No stack decision yet.

Define versioned contracts, precision, IDs, UTC, tenant/book scopes, errors and security. CI design: formatting, lint, build, unit, property, contract, integration, secret/dependency scanning, SBOM, migration/restore and E2E gates as applicable. No application CI yet. Pin dependencies and measure performance with reproducible workloads.

Critical test cases: concurrent wallet spend, exposure and RG; crash after every saga step; timeout after commit; duplicate or altered payload; stale/reordered event; TTL/fencing; replay; settlement reversal; cashout race; OIDC linking; tenant isolation; restoration and reconciliation. Require independent math/security review for critical changes.

Grafana global, per-service and appropriately scoped book dashboards from F0. Track latency, lag, errors, holds, pending/recovering operations, source freshness, reconciliation drift, journal failures, identity failures and callbacks. Logs structured/redacted, trace and correlation IDs. SLOs, retention and alert thresholds require ADR. No fabricated test results.
