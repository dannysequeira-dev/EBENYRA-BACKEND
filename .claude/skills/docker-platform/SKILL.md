---
name: docker-platform
description: Create and review Dockerfiles, Compose, builds, local development and deployable images.
---

# docker-platform

Read docs/engineering/container-platform.md. Each materialized service/gateway gets own image and Dockerfile. Multi-stage, locks, minimal nonroot runtime, exec entrypoint, readiness, SIGTERM, no secrets. Private DB/broker; per-service DB roles/volumes. Compose synthetic dev; production immutable digests. Run docker compose config, build, up --wait when runtime exists; check smoke/rollback, Hadolint, Trivy and SBOM. Never claim build ran if unavailable.
