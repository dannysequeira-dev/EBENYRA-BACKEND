# Owner approval — 2026-11-28

Owner explicitly approved documented ADR direction, technology selection and implementation, and requires Claude language skills, lint and Docker images for every deployable. Start Phase 001/F0 without redundant scope approval. No unmeasured benchmarks, unspecified house rules, accounting policy, provider contracts, jurisdiction, security certification or real-money release deemed approved.

## Selected baseline

Primary Java LTS (25 candidate; verify compatibility) / Spring Boot / Maven; PostgreSQL per persistent service; Kafka-compatible broker; optional ephemeral Redis; HTTP/OpenAPI and WebSocket; Docker/Compose local, immutable service images, Grafana/OpenTelemetry from F0. Go/Rust conditional on demonstrated need; C# alternative, not parallel default. Record exact supported versions, evidence and unresolved technical ADRs. Do not mark unspecified ADR details accepted.

## Execution

Haiku inventory; Opus plan/review; Sonnet implement approved scope. Proceed Phase 001 then F0; stop for material changes, unresolved high-risk financial/security decisions, real-provider activation, real-money launch or constitutional conflict. Existing code review/merge permission remains. All modules require Dockerfile, lint config and actual evidence.
