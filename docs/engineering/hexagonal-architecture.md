# Hexagonal architecture standard

Applies with the profile of [ADR-018](../adr/ADR-018-architecture-patterns.md). The package layout and
port/representation rules on this page are the standard for every profile other than Rich DDD (moderate or light
DDD, functional core, simplified CQRS and infrastructure-oriented); in this repository the only materialized
services that use it are Reconciliation and Recovery Control. Rich DDD services (Wallet, Ledger, Transactions
and every future Rich service) follow [ADR-026](../adr/ADR-026-modular-service-architecture.md) and the
[modular service architecture standard](modular-service-architecture.md); the gate refuses a package-only layout
for them, and the `adapter.in`, `adapter.out` and `application.port` packages below do not apply to them. The
transaction, concurrency, dependency inversion, purity and recovery requirements apply to both.

## Package layout

```text
com.ebenyra.<service>
  <Service>Application      entry point
  domain                    decisions and their types
  application               use cases (inbound ports) and view records
  application.port          outbound ports
  adapter.in.web            controllers and request records
  adapter.in.scheduling     schedulers and workers
  adapter.out.<technology>  persistence, http, outbox, metrics, guard
  config                    composition root and configuration properties
```

Create a package only when a real class belongs in it. A service without outbound HTTP has no
`adapter.out.http`.

## Dependency rules

| From | May depend on |
|---|---|
| `domain` | plain Java (no SQL, network, file or reflection API), the `common` modules except the technical ports of `common-application`, its own `domain` ([ADR-018 A1.1](../adr/ADR-018-architecture-patterns.md#a11-the-domain-may-not-use-all-of-the-shared-core)) |
| `application` | the above, its own `application`, the logging facade |
| `adapter` | `domain`, `application`, shared technical code, frameworks and drivers |
| `config` | everything in the service and shared technical code |

- `domain` and `application` import no Spring, JPA, JDBC, Kafka, HTTP, JSON or metrics library.
- An adapter never depends on an adapter of another kind. Inbound adapters call application
  services; they do not reach persistence.
- No package cycle. No service imports another service's classes.
- Only `config` and the application entry point name concrete adapters.

## Ports

- **Inbound:** a concrete application service named after its use cases. Controllers and workers
  call it.
- **Outbound:** an interface in `application.port`, named for what the application needs, with
  domain or view types. Technology names belong to the implementing adapter.
- Every top-level class in `adapter.out` implements an outbound port of its service or a technical
  port of `common.application.ports`. A port is implemented there, never in `config`.
- A port that reports an outcome the application must branch on returns it as a type, not as a
  technology exception.

## Controllers and workers

They authenticate, check the request shape and API limits, map, call one use case and map the
answer. A business decision, a transaction or a query in a controller is a defect.

## Transactions

The application opens them through the `UnitOfWork` port. An outbound HTTP adapter refuses to run
inside an active transaction. A write that publishes an event does both in one transaction.

## Transport and persistence representations

Add a separate type when shape or lifetime differs, such as string amounts on the wire against
`Money` in the domain. Otherwise one record serves, and a copy would be ceremony. Rows map directly
to domain types.

## Shared libraries

`common/java/` holds framework-free code: `common-domain` (money, errors, scope, identities), `common-application`
(technical effect ports such as `UnitOfWork`) and `common-recovery-trust` (signed statements and their verification).
`infrastructure/` holds technical mechanisms: `platform`, `dataaccess`, `outbox` and `recovery-admission`. Neither owns
a business concept. See the [module graph](modular-service-architecture.md#materialized-layout-spec-008).

## Functional core, simplified and infrastructure profiles

A functional core keeps decisions in pure functions and obeys the same dependency rules with the
core as `domain`. A simplified service may omit `domain` when it has no rule to protect, but keeps
ports at external boundaries. Gateways are organized by technical concern and hold no business
decision.
