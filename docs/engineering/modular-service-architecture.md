# Modular service architecture standard

Normative target for the Rich DDD + Hexagonal (Full DDD) profile in
[ADR-026](../adr/ADR-026-modular-service-architecture.md). Use the exact profile in
[ADR-018](../adr/ADR-018-architecture-patterns.md), ADR-020 and the service card. The
[registry](../architecture/service-profiles.json) is the machine-readable mirror. Other profiles
follow [the existing standard](hexagonal-architecture.md); never force a Rich template on them.

## Physical boundaries

Keep the repository path `services/<name>/` and one independently deployable service. For the
Java/Maven baseline, use a service aggregator and a domain aggregator with separate artifacts:

```text
services/<name>/
  pom.xml                           aggregator, packaging=pom
  <name>-application/               inbound REST, WebSocket, scheduling
    pom.xml
  <name>-container/                 composition root, executable and runtime config
    pom.xml
  <name>-dataaccess/                local database adapters, persistence mapping
    pom.xml
  <name>-messaging/                 broker listeners, publishers, message mapping
    pom.xml
  <name>-integration/               optional outbound HTTP/gRPC/other external adapters
    pom.xml
  <name>-domain/
    pom.xml                         aggregator, packaging=pom
    <name>-domain-service/          use cases, ports, application DTOs, orchestration
      pom.xml
    <name>-domain-core/             pure business decisions and domain types
      pom.xml
```

Domain-core, domain-service and container are mandatory for a materialized Rich service. Create
an adapter module only when it has a real responsibility; no empty modules or placeholder types.
The integration boundary is optional and must not be hidden in messaging or inbound application;
its packages group remote clients (`http`, `grpc`), `crypto`, `clocks`, `metrics` or another technology by
responsibility where applicable. A service with outbound HTTP coordination needs an outbound adapter, not an
exception to the dependency rule. Keep the existing `com.ebenyra.<service>` namespace with
hyphens normalized as in the current architecture gate. Do not rename package-sensitive contracts
or change artifact/image identity without checking every consumer. Only the container produces
the executable; the other artifacts are internal libraries, not separately deployed services.

## Dependency matrix

Arrows are compile-time dependencies, not runtime invocation order. Within one service:

| Module | May depend on internally | May use externally |
|---|---|---|
| domain-core | own core; pure common-domain primitives | language standard library, restricted to pure operations |
| domain-service | own core; pure common-domain and common-application contracts | minimal approved DI/logging facade; no driver, protocol or serialization dependency |
| application | own domain-service input ports, DTOs and permission names (`policies`); nothing of the core | inbound web/WS/scheduler framework; no outbound adapter |
| dataaccess | own domain-service output/dataaccess ports and own core | approved JDBC or JPA/Hibernate adapter (ADR-027), transaction adapter and generic infrastructure |
| messaging | own domain-service message ports and own core | approved message contracts, broker client, generic messaging infrastructure |
| integration | own domain-service output ports and own core if required | approved remote-client/technical libraries, generic infrastructure |
| container | own modules and shared technical wiring | runtime configuration and startup only |

Core must not depend on application contracts such as `UnitOfWork`, `OutboxWriter`, command
receipts, admission ports or other effects. It never imports Spring, JDBC/JPA, HTTP, Kafka,
Jackson, metrics, filesystem, reflection, network, or serialization APIs. Preserve ADR-018 A1.1
and deterministic clock/random inputs. No service imports another service, even via a test or
shared library shortcut for production code. No adapter depends on another adapter module.
No dependency cycles, service locators or reflective lookup that circumvent the graph.

In Java, POM dependency management is not a runtime dependency. Core and domain-service must
not inherit the current service parent's Spring Boot web/JDBC/Flyway dependencies or Boot
repackage execution. Use narrow parents/dependency management, explicitly declare allowed
module dependencies and check effective/transitive graphs. Domain-service may optionally use
minimal Spring DI annotations (`@Service`, constructor injection); prefer a plain implementation
wired in container (this repository goes further: the gate allows no Spring in domain-service, spec 008 D008-7). Do not import Spring transaction APIs or replace the explicit `UnitOfWork`
port with proxy-based transactions. Only container assembles concrete adapters and starts the
app. Avoid duplicate beans and scanning unrelated modules. No business logic in container.

## Semantic packages and contracts

Use language-native naming and a folder that matches every declared package. This is a Java
example; create only populated packages and adapt names idiomatically elsewhere:

```text
com.ebenyra.<service>.domain.core
  entities/                         aggregates and entities
  valueobjects/                     validated immutable values
  events/                           internal domain facts
  exceptions/                       domain failures
  services/                         pure domain services, interface + implementation as needed
  policies/                         pure rules, when useful
com.ebenyra.<service>.domain.service
  ports/input/service/              application-service interfaces
  ports/input/message/              inbound message/use-case interfaces
  ports/output/message/             publisher or durable event output contracts
  ports/output/                     other external effect contracts
  ports/dataaccess/                 repository, read, saga state and outbox storage interfaces
  dto/command/                      application commands
  dto/query/                        query inputs
  dto/response/                     application response/read views
  dto/message/                      transport-neutral integration inputs, when needed
  services/                         application-service implementations
  handlers/command/                 use-case handlers, where needed
  handlers/query/
  handlers/message/
  mappers/                          domain to application DTO mapping
  saga/                             owner-specific orchestration
  outbox/                           owner-specific fact mapping/orchestration, if required
  policies/                         service-owned permission names shared by inbound adapters, use cases and container
                                    configuration; no core dependency (owner decision D008-8)
com.ebenyra.<service>.dataaccess
  <aggregate>/entities/            persisted rows / records, NOT domain entities
  <aggregate>/repositories/         SQL/JDBC implementation details
  <aggregate>/mappers/              row <-> domain mapping
  <aggregate>/adapters/             implementations of domain-service ports
  outbox/                           service-owned outbox persistence, where needed
  inbox/                            service-owned inbox persistence, where needed
com.ebenyra.<service>.messaging
  listeners/                        external messages -> mapper -> inbound port
  publishers/                       outbound port -> message -> broker adapter
  messages/inbound/                 external versioned message types
  messages/outbound/
  mappers/                          domain/application types <-> integration messages
  outbox/relay/                     relay entry point, where enabled
com.ebenyra.<service>.integration
  http/ grpc/                       remote clients
  crypto/ clocks/ metrics/          technical adapters
  guard/                            concrete outbound protection-guard implementations (owner decision D008-9)
com.ebenyra.<service>.application
  rest/controllers/                 inbound transport only
  websocket/                        inbound transport only, where needed
  scheduling/                       inbound workers only, where needed
  exceptions/handlers/              transport exception mapping
  metrics/                          Transactions only: BacklogGauges (spec 008, E2)
com.ebenyra.<service>.container
  configuration/                    composition root and startup
```

No root package full of unrelated classes. A single service facade/implementation or startup
entry point may live in its owning module's root if it is the clear entry point; all entities,
value objects, exceptions, events, DTOs, ports, mappers and adapters live in semantic packages.
`ports` contains interfaces/traits/protocols only (and their signature-scoped types, not concrete
adapters). Name ports in the application's language, not after JDBC, Kafka or HTTP. In Java an
application service is an interface, e.g. `WalletApplicationService`, with a separate
`WalletApplicationServiceImpl`. A core domain service is a different concept: a pure rule that
belongs to no aggregate, with an interface and implementation when such a service exists.
Do not invent a domain service or an interface per handler where the aggregate owns the rule.

## Boundary mapping and dependency inversion

Use cases accept/return application DTOs and own orchestration. A controller authenticates,
validates shape and limits, maps transport-specific concerns if needed, calls an inbound port
and maps the response/error. It cannot see domain entities, repositories, concrete use-case
implementations, database/remote clients or business decisions. An approved transport-specific
request/envelope may be mapped to a domain-service DTO; otherwise consume the DTO directly.
Application DTOs, input ports and permission names state their own types and never depend on the
service's domain-core: a core enum or value is mirrored by a DTO type with the same constant names
and wire form, and a domain-service mapper converts. The stored form of a command receipt is a
persisted representation of dataaccess, behind a domain-service port with transport-neutral types.
When a controller must have a value stated by the core before other input is read (to keep the order of refusals), an
input-port operation does it with application types, as `WalletCommandService.captureAmounts` does (owner decision
D008-10); the controller never builds a core type and no domain rule is copied into a DTO.

Example (illustrative, not a new Wallet contract):

```java
public interface WalletApplicationService {
    BalanceDTO getBalance(GetBalanceQuery query);
}

public interface WalletRepository {
    Optional<Wallet> findByAccountId(AccountId accountId);
}
```

The implementation depends on the repository interface, not a repository class. A JDBC adapter
implements that port, maps the persisted `WalletRow` into `Wallet`, and reports explicit write
outcomes to the application. The application maps the domain result to `BalanceDTO`. Keep exact
current DTOs, error codes, amount representation and request hashes during migration. A mapped
persistence representation is required for persisted aggregates/domain events in the Rich
profile even when fields coincide; scalar results and read-only projections may use a dedicated
query view rather than creating an aggregate. Follow [ADR-027](../adr/ADR-027-service-persistence-strategy.md)
and the service registry: JdbcClient by default, ORM-first with justified JDBC for S01, S03, S06,
S10 and S15. JPA entities and ORM callbacks never own business decisions or enter the domain.
Keep row locking, conditional writes, uniqueness, fences, constraints, triggers, isolation and lock
order. Repositories expose explicit state transitions; never replace a safe conditional write by a
generic `save` or read-then-write. No persistence technology change in the existing migration.
For hybrid operations, prove common local transaction participation, flush/refresh semantics,
rollback and concurrency on real PostgreSQL. Flyway owns schema changes; no open-session-in-view.

## Transactions and distributed patterns

The application-service/handler owns `UnitOfWork` boundaries. State, command receipts, relevant
inbox effects, saga state and outbox facts that must agree commit together in the owning DB.
Preserve the ADR-002 and ADR-018 Amendment 1 multi-aggregate transaction exceptions. Every
remote step runs outside the transaction and keeps its stable operation ID, intent/payload hash,
receipt, lease and fencing semantics. Preserve retries, unknown-state recovery, compensation,
reconciliation and recovery admission, not just the happy path.

Domain events are in-process facts; integration messages are separate versioned contracts.
Map an outbound fact to a transport-neutral integration DTO in the use case; the outbox
persistence adapter maps it to the versioned durable envelope in the atomic state transaction.
A relay calls an input use case that claims/reads through a dataaccess port and publishes through
an output port implemented by messaging; mark publication in a separate local transaction after
broker acknowledgement. Generic infrastructure may provide the mechanism behind those ports.
Neither messaging nor dataaccess imports the other adapter. Publish the stored envelope, not a
reconstruction from mutable state. A listener validates/maps an external message and calls the
input contract. Its inbox deduplicates
in the same local transaction as effects, verifies payload conflict and acknowledges only after
commit. Assume at-least-once delivery, never transport exactly-once. Maintain stable event IDs,
causation/correlation, tenant/book scope, partition/order and schema compatibility. Use bounded
retries, observable backlog, controlled poison-message handling and replay; never silently discard
financial facts. ADR-015 retains outbox facts without publishing until a real consumer exists.

Saga business step graph, transitions, refusals and compensations belong to the owning domain and
application service. Generic infrastructure can coordinate claims, leases, retries and delivery,
not choose financial outcomes. Do not share saga state across service databases. A compensation
is a new idempotent business operation, not distributed ACID or a database rollback.

## Shared code and repository layout

General organization (materialize only needed libraries; preserve existing deployable paths). What exists today is in
[Materialized layout](#materialized-layout-spec-008):

```text
common/
  java/
    common-domain/                  pure AggregateRoot, entity/id, DomainEvent, value types
    common-application/             pure UnitOfWork and other generic application contracts
infrastructure/
  saga/<language>/                  generic execution and persistence mechanisms
  outbox/<language>/                generic append/relay mechanisms
  inbox/<language>/                 generic deduplication mechanisms
  messaging/<language>/             broker adapters, serialization/configuration
  dataaccess/<language>/            technical SQL/transaction support
  observability/<language>/         telemetry support
  platform/<language>/              cross-cutting technical security/recovery wiring as needed
contracts/
  api/                              interoperable versioned API contracts
  events/                           interoperable versioned integration schemas
  commands/                         interoperable versioned command schemas when required
services/
```

`libs/money` and `libs/platform` were the source of the migration inventory and no longer exist; do not
reintroduce a second copy of what they held. Preserve exact `Money`/currency semantics (ADR-006), request hashes,
derived IDs, canonical signed statements, trust anchors, verification, recovery fences, auth and
observability. Move pure domain primitives to common-domain only when genuinely shared; move pure
technical effect ports to common-application, never core. Keep recovery trust/authorization
contracts and implementation boundaries explicitly isolated; do not weaken ADR-019 through
ADR-025. Shared mechanisms have no service-specific entity, enum, error, business decision,
permission or dependency on a service; a `common` library is not a shared database. Prefer one
source of truth and remove superseded aliases when migration allows. No empty language directories.

## Materialized layout (spec 008)

This is what exists on the spec 008 branch. It is a subset of the general organization above: there is no `contracts/`,
`saga`, `inbox`, `messaging` or `observability` module.

```text
build/pure-parent                      parent of the framework-free modules, with the Enforcer ban
common/java/common-domain              money, errors, scope, identities
common/java/common-application         UnitOfWork, OutboxWriter, IdempotentCommands, admission types, Actor
common/java/common-recovery-trust      canonical and signed statements, lift and reopening verification
infrastructure/platform/java           service authentication, transport policy, errors, correlation, strict JSON
infrastructure/dataaccess/java         Spring UnitOfWork, command receipts
infrastructure/outbox/java             outbox append, consumer inbox
infrastructure/recovery-admission/java fence lease client, admission gate, epoch header filter
services/parent                        parent of the executables
services/{wallet,ledger}               domain (core, service), application, dataaccess, container
services/transactions                  the same, plus integration
services/{reconciliation,recovery-control}  one module each (moderate profile)
```

The diagram shows the compile dependencies that the POMs declare between these modules; test-scope dependencies are
left out. `<s>` stands for a Rich service. The dashed edges exist in Transactions only.

```mermaid
graph TD
  subgraph common
    CD[common-domain]
    CA[common-application]
    CT[common-recovery-trust]
  end
  subgraph infrastructure
    IP[platform]
    ID[dataaccess]
    IO[outbox]
    IR[recovery-admission]
  end
  subgraph service["one Rich service"]
    CORE["s-domain-core"]
    SVC["s-domain-service"]
    APP["s-application"]
    DA["s-dataaccess"]
    INT["transactions-integration"]
    CON["s-container"]
  end

  CA --> CD
  CT --> CD
  IP --> CD & CA
  ID --> CD & CA
  IO --> CD & CA & IP
  IR --> CD & CA & CT & IP

  CORE --> CD
  SVC --> CORE & CD & CA
  SVC -.-> CT
  APP --> SVC & CD & IP
  DA --> SVC & CORE & CD & CA
  INT -.-> SVC & CORE & CD & CA & IP & IR
  CON --> SVC & APP & DA
  CON -.-> INT
  CON -->|own POM| IP & ID & IO & IR
```

`services/parent` carries the Spring Boot repackage execution and only the runtime starters that every executable shares
(web, JDBC, Flyway with its PostgreSQL support, the PostgreSQL driver, Actuator, OpenTelemetry and the Prometheus
registry). It declares no `com.ebenyra` module: each executable declares the infrastructure modules its own wiring uses
in its own POM. The financial containers and Reconciliation take the platform, the transaction boundary, the outbox and
the recovery admission fence; the Recovery Control plane takes the platform and the transaction boundary only (it has no
outbox table and does not wire the fence; the fence module is a test dependency there). Adapter libraries (application,
dataaccess, integration) declare the Spring module they use, not a starter. The module graph test judges all of this
(see architecture testing). `common-domain`, `common-application`,
`common-recovery-trust`, domain-core and domain-service take `build/pure-parent`; adapters take the root POM.
Domain-service uses no Spring at all, stereotypes included, and the container wires every use case (spec 008, D008-7).

### Build and run

The gate builds in Docker. The entry point of each Rich service is `com.ebenyra.<service>.container.<Service>Application`,
and its Flyway migrations and `<service>.yml` are resources of the container module.

```sh
docker compose run --rm test                        # full Maven build with all tests; then docker compose down
sh scripts/check-local.sh                           # mandatory local gate
sh scripts/check-images.sh                          # mandatory image gate
docker build -f services/wallet/Dockerfile .        # one image, built with -pl services/wallet/wallet-container -am
docker compose -f deploy/compose.sandbox.yaml up --build   # synthetic sandbox
```

The executable jar is `services/<service>/<service>-container/target/ebenyra-<service>-<version>-exec.jar`. A
`services/<service>/target` left by a build from before the migration makes SpotBugs judge the old classes; delete it
once.

## Equivalent layout in an approved language

Language selection is independent of architecture profile. ADR-013 currently approves Java only.
The following mappings specify what a future *approved* runtime must enforce, not adoption of
additional languages or toolchains:

| Language | Physical boundary | Contracts and wiring | Enforce |
|---|---|---|---|
| Java | Maven reactor modules; executable container only | interfaces; constructor injection | effective POM/Enforcer, module graph, ArchUnit and source checks |
| Rust | Cargo workspace, separate crates and container binary | traits; explicit injection/generics | Cargo metadata/dependency graph, import checks and tests |
| Go | separate packages under `internal`, container under `cmd`; separate modules where justified | narrow interfaces; explicit constructors | import graph, build and architecture tests |
| Python | separate importable packages with dependency isolation; composition entry point | `Protocol`/ABC; explicit wiring | import graph/architecture tests, packaging and type checks |
| C#/.NET | separate projects and host project | interfaces; constructor injection | project references, compiled architecture tests |

Match the conceptual dependency matrix and semantic package roles using idiomatic language tools.
Do not use dynamic imports, reflection, re-exports or global registries to bypass boundaries.
A new language ADR must pin tooling and add both positive and controlled-negative architecture
checks to the local Docker gate before service implementation. Services exchange interoperable
versioned contracts, never shared domain implementations across languages.

## Acceptance

See [architecture testing](architecture-testing.md) and the
[migration handoff](../delivery/architecture-migration.md). An allowed build graph is necessary,
not sufficient: independent review must verify ownership of rules, mappings, transaction
semantics, recovery evidence, SQL concurrency, wire compatibility and absence of business logic
in adapters. Preserve every existing gate; no production approval follows from a refactor.
