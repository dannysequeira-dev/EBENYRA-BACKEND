# Technology decision proposal (ADR-013–016)
Status: historical proposal; the accepted decisions in [ADR-013 through ADR-016](../adr/README.md)
govern actual implementation. ADR-013 adopts Java 25, Spring Boot 4.1.3 and Maven.
[ADR-027](../adr/ADR-027-service-persistence-strategy.md) supersedes its blanket no-ORM rule:
JdbcClient remains the default; five registered services use ORM-first with justified JDBC.
The language-neutral layout in
[ADR-026](../adr/ADR-026-modular-service-architecture.md) does not approve another runtime; all
alternative language entries below are conditional proposals requiring a superseding ADR.

## Runtime shortlist
| Option | Advantages | Trade-offs | Proposed use |
|---|---|---|---|
| Java on supported LTS, Spring Boot | mature transactional ecosystem, validation, OIDC, observability, broad hiring | warm-up/memory, tuning | default for transactional, governance and orchestration services |
| Go | lightweight processes, concurrency, simple deployment | decimal and domain libraries require careful selection | feed adapters/read-side workers only if justified |
| Rust | predictable memory, strong types, native performance | specialist hiring, build complexity, integration effort | isolated deterministic pricing/payoff kernel only if benchmark warrants |
| C# / ASP.NET Core | strong runtime, ecosystem and Azure integration | second ecosystem cost | alternative to Java, not parallel default |
Prefer one primary backend language initially. Avoid premature FFI or a separate math runtime; deterministic shared payoff library with independently versioned rule packs. Compare supported versions and licenses using official documentation at execution; pin exact runtime, images, build tooling and dependency lock/checksum after approval.

## Data and messaging
Default candidate PostgreSQL for each persistent service, separate DB, role, migrations and restore test; no cross-service SQL. A shared managed cluster may host isolated DBs in sandbox, with resource/failure isolation evaluated before production. Redis only optional ephemeral cache or acceleration; never monetary truth or authoritative lock without proof. Document store only with demonstrated workload and recovery advantage. ClickHouse, DuckDB, OpenSearch excluded as service DB defaults. Kafka-compatible broker candidate for durable ordered streams/outbox; compare RabbitMQ and managed cloud brokers for replay, ordering, delivery, operational cost, portability. Partition by appropriate tenant/aggregate key; no transport exactly-once assumption. Synchronous HTTP/OpenAPI initially; evaluate gRPC for measured hot paths. Schema registry or versioned JSON Schema/AsyncAPI with compatibility check.
 
## Platform
Containers with digest pinning; local isolated environment, then portable Kubernetes or managed container platform based on operational capacity. Evaluate AWS/Azure primary region and hybrid only when justified; do not stretch transactions across clouds. OTel instrumentation, Grafana dashboards global/per service, Prometheus-compatible metrics, Loki-compatible logs and trace backend; compare existing managed alternatives. Secret manager, IaC, least privilege, CI artifact signing/SBOM and tested backups. No public exposure of internal brokers/DBs.

## Evidence before acceptance
Measure repeatable synthetic read, quote, financial reservation and publish workloads; report p50/p95/p99, throughput, CPU/memory, cold start, cost assumptions, correctness and failures on stated hardware. Crash/restart outbox and restore isolated DB; check ordering/replay. Evaluate hiring/maintenance and licensing. Record rejected alternatives and migration/rollback per ADR. No numeric production SLO until traffic model and operations sign-off. If benchmark inconclusive choose operational simplicity and record why.

## Owner approval and tooling

See [recorded approval](owner-approval.md) and [Docker platform](../engineering/container-platform.md). Approved baseline and permission to start are recorded; remaining technical evidence and unspecified decisions are not deemed resolved.
