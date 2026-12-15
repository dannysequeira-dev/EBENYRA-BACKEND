# C10 (T10.6): Maven dependency narrowing and the inheritance gate

Base: `5099f89` plus the uncommitted amendment. No production source, resource, Dockerfile, SQL, golden or Plugin
configuration is changed: the change is POM-only, plus the gate. Executable artifact names (`ebenyra-<service>-0.1.0-SNAPSHOT-exec.jar`),
`spring.config.name`, Flyway locations, resources, the Boot repackage execution, Checkstyle, SpotBugs and Spotless are unchanged.

Method: `mvn compile dependency:tree` per module in the pinned Maven container before and after the change (the
effective, transitive tree), the `target/dependencies.txt` that the gate already reads, and the imports and beans of every
module's `src/main` and `src/test`.

## 1. What the persistent service parent supplied

Before, `services/parent` declared, for every executable and everything that took it: `ebenyra-infrastructure-platform`,
`-dataaccess`, `-outbox`, `-recovery-admission`, and the Boot web, JDBC, Flyway (+ `flyway-database-postgresql`),
PostgreSQL driver, Actuator, OpenTelemetry starters and the Prometheus registry. Only the five executables take it
(the module graph test already refused any other module).

## 2. What each module actually uses

| Module | Uses (imports, beans, resources) | Infrastructure it declares now |
|---|---|---|
| wallet-container, ledger-container | Boot application and wiring, `UnitOfWork` bean (`DataaccessAutoConfiguration`), `OutboxWriter` bean (`OutboxAutoConfiguration`), `FenceConfiguration`, platform filters, Flyway + resources, `CommandReceipts` (wallet) | platform, dataaccess, outbox, recovery-admission |
| transactions-container | the same, plus `RestClient.Builder` (auto-configured) for three downstream clients | the same four, plus `spring-boot-starter-restclient` |
| reconciliation | `UnitOfWork`, `OutboxWriter` (`OutboxReconciliationEvents`), `FenceConfiguration`/`FenceProperties`/`FenceMonitor`, platform `Caller`/`TransportPolicy`, `RestClient.Builder`, `common.domain`, `common.application`, `common.recoverytrust` | the same four, `spring-boot-starter-restclient`, the three commons (they were transitive) |
| recovery-control | `UnitOfWork` (11 services), platform `Caller`/`CallerPolicy`/`ServiceAuthProperties`, `common.domain`, `common.application`, `common.recoverytrust`, JDBC, web, scheduling; **no outbox table, no `OutboxWriter` use, no fence wiring** (it issues the leases) | platform, dataaccess, the three commons; recovery-admission only in test scope (`WatermarkRegressionIT` uses `LeaseSource`) |
| *-application | `org.springframework.web.bind` (controllers), Micrometer (transactions), `@Scheduled` (transactions), platform `Caller` | platform, own domain-service, `spring-web` (transactions also `spring-context`, `micrometer-core`) |
| *-dataaccess | `JdbcClient`/`jdbc.core`, stereotypes, `javax.sql`, `dao`, Jackson (wallet) | `spring-jdbc` and `spring-context` (instead of `spring-boot-starter-jdbc`) |
| transactions-integration | `RestClient`, `JdkClientHttpRequestFactory`, `RestClientException`, `spring-tx`, Micrometer, Jackson, platform, recovery-admission | `spring-web` (instead of `spring-boot-starter-restclient`; the auto-configuration is the container's) |
| infrastructure-platform | servlet filters, `spring-web`, Boot web/Jackson/SSL, `ObjectMapper` customization | unchanged: `spring-boot-starter-webmvc`, `spring-tx` |
| infrastructure-dataaccess, -outbox | `@AutoConfiguration`, `JdbcClient`, `spring-tx`, Jackson | unchanged: `spring-boot-starter-jdbc`, `jackson-databind` |
| infrastructure-recovery-admission | filter, `JdbcClient`, `spring-tx`, Micrometer | unchanged |
| common-*, domain-core, domain-service | pure; domain-service only `slf4j-api` | unchanged; `build/pure-parent` still bans Spring, Jakarta, drivers, Flyway, Jackson, Micrometer, Hibernate and Kafka transitively |

The infrastructure modules keep their starters on purpose: they are the Boot auto-configuration and filter modules
(`META-INF/spring/...AutoConfiguration.imports`), so narrowing them would change the classpath that their consumers
rely on for auto-configuration, without a justified gain; the executables keep Boot web, JDBC, Flyway, Actuator,
OpenTelemetry and the Prometheus registry in the parent because all five are web services with an owned, migrated
database, a `/actuator/health/readiness` Docker healthcheck (every Dockerfile) and `health,prometheus` exposure
(every `<service>.yml`). That is the whole of the justified shared list (`ModuleGraph.INHERITED_DEPENDENCIES`).

## 3. Effective classpath before and after

Compared on `dependency:tree` artifact sets (all scopes):

| Executable | Result |
|---|---|
| wallet, ledger, transactions, reconciliation | identical artifact set and scopes |
| recovery-control | `ebenyra-infrastructure-outbox` is gone; `ebenyra-infrastructure-recovery-admission` is `test` instead of `compile`; nothing else differs |
| wallet/ledger/transactions-dataaccess | `spring-boot-starter-jdbc` and its Boot/Hikari closure is gone (65, 33 and 63 artifacts become 59, 15 and 57); `spring-jdbc`, `spring-context` and `spring-tx` remain |
| transactions-integration | `spring-boot-starter-restclient` and `spring-boot-restclient` are gone from the module; the container declares the starter |
| wallet/ledger/transactions-application | declared `spring-web` instead of the starter; the starter still arrives through `infrastructure-platform`, so the resolved set is unchanged |

The one runtime difference is the recovery-control plane losing an unused bean, section 4.

## 4. Bean inventory and goldens

There is no bean-inventory golden for the recovery control plane (`goldens/beans` holds wallet, ledger, transactions,
reconciliation and reconciliation-scheduled), so no golden is edited. The recovery control plane no longer
registers `OutboxAutoConfiguration` and the `outbox` bean: it has no outbox table and nothing injects `OutboxWriter`,
so the bean was unused. No HTTP, persisted or meter golden changes. The four goldens that exist are not touched and
still match, because their classpaths are identical.

## 5. The gate

`tests/architecture` (`ModuleGraph`, `Reactor`, `ModuleGraphTest`):

- `Reactor.Pom` now carries the entries of each POM's own `dependencies` element.
- `inheritedViolations`: for every POM of the reactor, every dependency declared by an ancestor POM must be on
  `INHERITED_DEPENDENCIES` for that ancestor (the service parent: the eight shared runtime starters; every other parent,
  the root and every aggregator: none). A `com.ebenyra` module can never be inherited. The test also pins the parent's
  declared set to the list exactly (neither an addition nor a removal passes unnoticed) and that all five executables
  take it.
- `declarationViolations`: an executable may declare, in production scope, only the infrastructure modules that
  `EXECUTABLE_INFRASTRUCTURE` justifies for its service (an unlisted service may declare none); a dataaccess,
  application, messaging, integration, domain-core or domain-service module may not declare a Spring Boot starter (the
  test starter is allowed in test scope). The test also asserts each executable declares exactly its list.
- Fixtures: a compliant parent plus executable; an infrastructure module inherited from the service parent; a dependency
  added to the root (inherited by every module below it); an executable declaring an infrastructure module its service does
  not wire; an unlisted service; a library declaring a starter, with the test starter accepted. No exception list exists.

## 6. Verification

Recorded in the final report of the task: `sh scripts/format.sh`, the full `docker compose run --rm test`, the five image
builds, a clean-repository build with an empty local repository, and Markdown lint.
