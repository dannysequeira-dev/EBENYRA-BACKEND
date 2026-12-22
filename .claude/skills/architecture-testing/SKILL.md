---
name: architecture-testing
description: Write, run, extend or review the mandatory EBENYRA architecture gate for service profiles, physical build modules, module dependency graph, semantic packages, admission allow list, positive and controlled-negative fixtures, and equivalent checks for separately approved languages.
---

# architecture-testing

Read [architecture testing](../../../docs/engineering/architecture-testing.md),
[ADR-018](../../../docs/adr/ADR-018-architecture-patterns.md),
[ADR-026](../../../docs/adr/ADR-026-modular-service-architecture.md) and the
[profile registry](../../../docs/architecture/service-profiles.json). The gate is `tests/architecture`
(ArchUnit, `ModularRules`, `ArchitectureRules`, `ModuleGraph`, `Reactor`, `BuildGuards`, `RegistryTest`) and runs in `mvn verify`.

1. Register every deployable and build module in the registry under its profile, with `layout_state`
   and `modules` (`modular` for every materialized Rich service, `profile-native` for the others).
   Validate registry/cards, the actual recursive reactor, source roots and complete production class
   discovery. Tests inspect current build artifacts, not installed or test classes. No legacy
   Rich layout or package-only Rich service exists or may be allowed.
2. For a Rich service enforce physical module direction, effective/transitive dependencies from
   `target/dependencies.txt` (every scope but test), pure core, domain-service allow list, interface-only
   ports with a separate `Impl`, inbound code that sees only input ports, DTOs and `policies`, and
   `applicationContractsHideTheCore` (no core type in DTOs, input ports, permission names or inbound code),
   separate persisted/message types, independent adapter slices, container-only wiring, no cross-service
   or shared-to-service dependency, and semantic packages matched exactly (`ModularRules.semanticPackages`;
   a package below or beside a listed one is refused). Keep non-Rich package-layout rules intact.
3. Enforce the build graph: only containers and single-module services take `services/parent`, which
   carries the Spring Boot repackage and only the justified shared starters
   (`ModuleGraph.INHERITED_DEPENDENCIES`); no POM inherits any other dependency or a `com.ebenyra` module;
   executables declare their infrastructure modules (`ModuleGraph.EXECUTABLE_INFRASTRUCTURE`); library
   modules declare no Spring Boot starter; pure modules take `build/pure-parent` and its Enforcer ban.
   Enforce ADR-027: ORM only in registered ORM-first services' dataaccess, container or single module;
   never in core, domain-service, inbound modules or JDBC-only services.
4. Preserve every specialized financial, recovery, schedule and transaction guard. A fenced service opens
   writes only through the `UnitOfWork` allow list (`admitted`, `admittedWith`, `admittedCall`,
   `admittedRun`; `readOnly` and `snapshot` write nothing); every other entry point, `call` included, is
   refused with no exception (matched by full signature). A fenced service also uses no Spring transaction
   API and no reflection, a modular domain-service holds no stored documents (`IdempotentCommands`), `policies` know
   only the JDK and common-domain, and reactor POMs (profiles included) declare no computed coordinates.
   Replace a rule only with an approved, equally strict or stronger one.
   Every new or changed rule gets a compliant fixture and a controlled-negative fixture in the same
   change; prove the former passes and the latter fails and is named. Prevent vacuous checks,
   unregistered nested modules, placeholder types and stale build artifacts. Never freeze, ignore or
   exclude a violation, and never add a rule exception without an update to the spec exception ledger
   and owner review.
5. Run `sh scripts/check-local.sh` and the applicable image/DR gate without filtering output or exit
   code. Record exact SHA and actual evidence. Independent review covers semantic invariants that
   structure cannot show.

A separately approved non-Java runtime must use equivalent native module/import graph checks
and fixtures integrated into the same local gate. Do not adopt new tooling or GitHub Actions
implicitly. Rule changes require an ADR/standard update and independent review.
