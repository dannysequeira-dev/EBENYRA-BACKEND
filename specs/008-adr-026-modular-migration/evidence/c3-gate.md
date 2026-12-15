# C3 architecture gate capability evidence

No service production code moved. Wallet, Ledger and Transactions are `legacy-rich-allowed`;
Reconciliation and Recovery Control are `profile-native`. No service is `modular`, so the modular
Rich rules have run only against fixtures.

The rule catalogue, the module graph matrix and the limits of the gate are in
[architecture testing](../../../docs/engineering/architecture-testing.md).

## Changes to what the gate inspects

| Change | Where |
|---|---|
| Registry schema 3: `layout_state`, `modules`, `shared_modules`; the gate reads it | `Registry`, `service-profiles.json` |
| Reactor read recursively; unregistered, missing and out-of-reactor modules fail; source roots come from it | `Reactor`, `SourceTree` |
| Resolved dependencies of every module judged against the matrix | `ModuleGraph`, root POM |
| Only executables take `services/parent`; pure modules take `build/pure-parent` | `ModuleGraph.parentViolations` |
| Enforcer `bannedDependencies` (transitive) on the three common modules | `build/pure-parent` |
| Modular Rich rules | `ModularRules` |
| `LiftVerifier` added to the admission list | `ArchitectureRules` |
| Routine scheduling selects `schedule` and `scheduling`, was vacuous for Transactions | `ArchitectureRules` |
| No JDK escape and no secret in verification code; ORM follows the registry | `ArchitectureRules` |

No existing rule was removed or relaxed. The former checks "no module nested below services" and
"shared modules equal a hard-coded map" are replaced by the recursive registry and reactor agreement.

`infrastructure/platform/java` used only the `org.springframework.dao` exception types of
`spring-boot-starter-jdbc`, so it now depends on `spring-tx`; `services/parent` still brings JDBC.

## Fixtures

| Subject | Test | Fixtures |
|---|---|---|
| Legacy and profile-native rules, including the new ones | `RuleDetectionTest` | `archfixtures/compliant`, `archfixtures/violations`, `archfixtures/sharedcompliant` |
| Modular Rich rules, ORM policy, modular scheduling | `ModularRuleDetectionTest` | `archfixtures/modular/compliant`, `archfixtures/modular/violations` |
| Module graph edges, parents, list parsing | `ModuleGraphTest` | synthetic dependency lists and POM records |
| Registry consistency, reactor agreement | `RegistryTest` | synthetic JSON and temporary directories |

## Readings of the specification that need review

- Admission in modular domains: the core sees no admission or fence type. The domain service sees
  `AdmissionGate` and `AdmissionMode` (plan 008 says its use cases use them) and, in Transactions only,
  `ReopeningVerifier` and `LiftVerifier` (E1). The legacy rule over `<service>.domain` is unchanged.
- The type `java.nio.charset.StandardCharsets` is permitted to the common modules: common-domain and
  common-recovery-trust use it. Everything else of the JDK escape packages is refused to them.
- The dependency list holds all scopes, not only `includeScope=runtime`; every scope but `test` is
  judged, so a `provided` dependency is seen.
- Added beyond the task list: outbound adapters see only ports, DTOs and the core of their domain
  service (the dependency matrix of the modular standard); each module's sources must lie below its
  package; schedulers must lie in a scheduling package.

## Results

Run on the working tree on top of `3fc7610`, not yet committed.

| Check | Result |
|---|---|
| `sh scripts/format.sh` | exit 0 |
| `mvn -DskipITs verify` in the Compose `test` service on the working tree | BUILD SUCCESS, 11:08 min |
| Same from a fresh copy without `target`, `-Dmaven.repo.local=/tmp/m2empty -DskipITs` (T3.5) | BUILD SUCCESS, 2:51 min |
| Enforcer negative: `spring-core` added to common-domain in a throwaway copy | BUILD FAILURE, `org.springframework:spring-core:jar:7.0.11 <--- banned` |
| `docker build --target build -f services/wallet/Dockerfile .` | exit 0 |
| `sh scripts/check-dockerfiles.sh` | exit 0 |
| Compose `lint` service (markdownlint) | 0 issues in 182 files |

Architecture tests: 284 run, 0 failures, 0 errors, 0 skipped (`ProductionArchitectureTest` 110,
`RuleDetectionTest` 60, `ModuleGraphTest` 55, `ModularRuleDetectionTest` 40, `RegistryTest` 17,
`FlywayHistoryTest` 2).

Not run: integration and end-to-end tests (`-DskipITs`), the full local gate, the image gate and the
independent architecture review of T3.5.

## Follow-up of the independent architecture review

The review of commit `e2deb35` found no blocker and these gaps, closed here.

| Finding | Change |
|---|---|
| M1 declared package not tied to the compiling module | every class file of a module output lies below the module package |
| M2 modular services lost slice independence | `adapterSlicesAreIndependent`; messaging slices share `messages` and `mappers` |
| M3 data access could use HTTP types | `org.springframework.http` and `infrastructure.platform` refused |
| M4 Spring stereotypes in domain-service | decision D008-7: none, the container wires everything. Stricter than ADR-026 permits, not an exception |
| M5 domain secrets | `holdsNoSecrets` on `<root>.domain`; JDK escapes were already refused by the purity rules |
| Low | no remote client in messaging; `outbox.relay` is a scheduling package; meta annotated `@Scheduled`; saga retry exemption by full name; `application.metrics` for Transactions only; escape check on common-application; `BuildGuards`; ORM-first ids pinned; legacy allowlist only shrinks; `StandardCharsets` type only |

Wallet, Ledger and Transactions domain and application sources use no key factory, signature, key,
environment or property access, no JDK escape API and no Spring, so no exception is needed for the
modular layout.

C6 note: the saga retry exemption names the input port
`com.ebenyra.transactions.domain.service.ports.input.service.SagaRecoveryService` and
`...domain.service.services.SagaRecoveryServiceImpl`; other names would be judged as recovery.
`JdbcIntentDecisions` uses `HttpStatus` and `HttpErrors`, which the modular data access refuses.

### Follow-up results

Run on the working tree on top of `e2deb35`, not yet committed.

| Check | Result |
|---|---|
| `sh scripts/format.sh` | exit 0 |
| `mvn -DskipITs verify` in the Compose `test` service on the working tree | BUILD SUCCESS |
| Same from a fresh copy without `target`, `-Dmaven.repo.local=/tmp/m2empty -DskipITs` | BUILD SUCCESS, 3:04 min |

Architecture tests: 310 run, 0 failures, 0 errors, 0 skipped (`ProductionArchitectureTest` 112,
`RuleDetectionTest` 65, `ModuleGraphTest` 55, `ModularRuleDetectionTest` 51, `RegistryTest` 20,
`BuildGuardsTest` 5, `FlywayHistoryTest` 2). Not run: integration and end-to-end tests, the full local
gate and the image gate.

## Gate test relocation

| Baseline test method | Now |
|---|---|
| `ProductionArchitectureTest#theGateInspectsEveryProductionService` | `theGateInspectsEveryRegisteredModule`; the directory registration check is in `theRegistryAndTheReactorDescribeTheSameModules` |
| `ProductionArchitectureTest#layerRulesHoldForEveryService` | `layerRulesHoldForEveryPackageLayoutService`; isolation and scheduling in `crossCuttingRulesHoldForEveryService` |
| `ProductionArchitectureTest#remoteAdaptersRefuseOpenTransactions` | the same rule, one dynamic test per service in `layerRulesHoldForEveryPackageLayoutService` |
| `RuleDetectionTest#everyLayerRuleAcceptsACompliantService` and the other baseline methods | same names |

## Commit gate and independent review

The statement above that the full gate was not run describes the implementation run. The commits `e2deb35` and
`ed778e4` each passed the local gate (exit 0; architecture 284 and 310 tests, financial E2E 400). The independent
architecture review found five medium and several low gaps; `ed778e4` closes them.
