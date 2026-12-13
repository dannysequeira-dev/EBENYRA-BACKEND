# Engineering standards

English only. One spec per scoped vertical slice. Identify S/D IDs, invariants, acceptance, non-goals and open decisions. The stack is decided in [ADR-013 to ADR-016](../adr/README.md): Java 25, Spring Boot, a private PostgreSQL database per service, HTTP/JSON with transactional outbox. Hosting and cloud remain open; ClickHouse, DuckDB and OpenSearch are not preferred service databases.

Architecture follows [ADR-018](../adr/ADR-018-architecture-patterns.md): see
[domain-driven design](domain-driven-design.md), [hexagonal architecture](hexagonal-architecture.md)
and [architecture testing](architecture-testing.md). [ADR-026](../adr/ADR-026-modular-service-architecture.md)
adds the [modular Rich DDD standard](modular-service-architecture.md), independent of runtime choice.
The [profile registry](../architecture/service-profiles.json) preserves current assignments. Follow the
[migration handoff](../delivery/architecture-migration.md) before feature work. The current ArchUnit
and local Docker gates remain mandatory. [ADR-027](../adr/ADR-027-service-persistence-strategy.md)
approves ORM-first/hybrid persistence for the five registered services, JdbcClient elsewhere.
It authorizes no technology swap during the existing structural migration.

Define versioned contracts, precision, IDs, UTC, tenant/book scopes, errors and security. CI design: formatting, lint, build, unit, property, contract, integration, secret/dependency scanning, SBOM, migration/restore and E2E gates as applicable. Gates run locally ([local quality](local-quality.md)). Pin dependencies and measure performance with reproducible workloads.

Critical test cases: concurrent wallet spend, exposure and RG; crash after every saga step; timeout after commit; duplicate or altered payload; stale/reordered event; TTL/fencing; replay; settlement reversal; cashout race; OIDC linking; tenant isolation; restoration and reconciliation. Require independent math/security review for critical changes.

Grafana global, per-service and appropriately scoped book dashboards from F0. Track latency, lag, errors, holds, pending/recovering operations, source freshness, reconciliation drift, journal failures, identity failures and callbacks. Logs structured/redacted, trace and correlation IDs. SLOs, retention and alert thresholds require ADR. No fabricated test results.

## Local quality and self-hosted delivery
Owner decision 2026-11-28: no GitHub Actions, including self-hosted runners, and no hosted CI/CD. GitHub is source control/PR review only. Mandatory local Docker checks before commit, push, PR, merge and pull. Install repo hooks with scripts/install-hooks.sh; publish with scripts/push-checked.sh (it runs both gates first unless valid evidence for that exact commit exists; pre-push only verifies that evidence); use scripts/pull-checked.sh because Git has no native pre-pull hook. Future pipeline controller and executors must be self-hosted on EBENYRA infrastructure, to be selected later. See docs/engineering/local-quality.md.

The optional [repository knowledge graph](knowledge-graph.md) helps navigation. It is not an authority or a gate.
