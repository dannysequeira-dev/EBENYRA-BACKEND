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
- `java.nio.charset` is permitted to common-domain and common-recovery-trust: both use
  `StandardCharsets`. Every other JDK escape package is refused to them.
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

## Gate test relocation

| Baseline test method | Now |
|---|---|
| `ProductionArchitectureTest#theGateInspectsEveryProductionService` | `theGateInspectsEveryRegisteredModule`; the directory registration check is in `theRegistryAndTheReactorDescribeTheSameModules` |
| `ProductionArchitectureTest#layerRulesHoldForEveryService` | `layerRulesHoldForEveryPackageLayoutService`; isolation and scheduling in `crossCuttingRulesHoldForEveryService` |
| `ProductionArchitectureTest#remoteAdaptersRefuseOpenTransactions` | the same rule, one dynamic test per service in `layerRulesHoldForEveryPackageLayoutService` |
| `RuleDetectionTest#everyLayerRuleAcceptsACompliantService` and the other baseline methods | same names |
