---
name: docker-platform
description: Build/review Dockerfiles, Compose and deployable images.
---

# docker-platform

Each materialized service/gateway gets own image. Multi-stage, locks, nonroot, health/readiness, SIGTERM, no secrets. Private DB/broker, per-service roles. Compose synthetic dev, immutable production digests. Hadolint, Trivy, SBOM. Never claim a build ran without evidence.

Before a push, `sh scripts/push-checked.sh` runs the image gate outside the Git transport; never run a long gate inside a Git hook (idle connection, exit 141). See docs/engineering/local-quality.md.
