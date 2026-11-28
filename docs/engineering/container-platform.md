# Docker-first platform

Every materialized deployable service, worker and gateway has its own image. Root Compose currently runs Markdown lint only; application runtime does not exist. No fake service containers.

- Each service has Dockerfile, health/readiness, graceful shutdown, environment contract, resource limits and independent image. Libraries are build artifacts.
- Multi-stage builds, locked dependencies, supported digest-pinned release bases, minimal nonroot runtime, exec entrypoint, no secrets in layers/args/logs. Hadolint, Trivy, SBOM, provenance and digest promotion.
- Compose grows per slice: API/WS gateways, Identity, private PostgreSQL DBs/roles, broker, optional Redis, OTel/Grafana and actual domain services. Synthetic only. Private networks, no public DB/broker ports by default, readiness dependencies, named volumes, migration/restore. No privileged containers or Docker socket mounts.
- CI runs same lint/test/build and container smoke, compatibility, rollback and recovery. Production immutable digests and approved orchestration; Compose is not production HA.
- Coordinate frontend via explicit gateway URL/network; independent repo lint. Document fixture seed and commands, never real-money credentials.

Current commands: `docker compose config` and `docker compose run --rm lint`. Markdownlint image version-tagged; verify/pin digest in supply-chain review. Initial rules are deliberately narrow; tighten incrementally. Docker has not been executed here. Once runtime exists, add `docker compose up --build --wait` and actual health/smoke checks.
