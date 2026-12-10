# ADR-016 — Platform, observability and delivery

- Status: accepted for local containers and telemetry; hosting and CI/CD deferred by the owner
- Date: 2026-11-28
- Owner: Danny Sequeira
- Affects: all deployables

## Decision

- Every deployable has its own Dockerfile and image: multi-stage, digest-pinned bases, non-root,
  health and readiness checks, graceful shutdown, no embedded secrets.
- Docker Compose is the synthetic local environment only; it is not a production topology.
- Telemetry: Micrometer metrics in Prometheus format, OpenTelemetry traces over OTLP, structured
  JSON logs, Grafana for global and per-service dashboards.
- Quality gates run locally in containers ([local quality](../engineering/local-quality.md)).
- No GitHub Actions, hosted CI/CD or external pipelines. CI/CD, registry, cloud, orchestrator and
  secret manager selection are deferred to future EBENYRA-controlled infrastructure.

## Consequences, risks and rollback

Local hooks can be bypassed through the GitHub UI or API, so reviewers must check evidence.
Rollback is reverting to the previous image tag built from the prior commit.
