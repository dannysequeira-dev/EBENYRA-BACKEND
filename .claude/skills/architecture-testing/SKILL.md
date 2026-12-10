---
name: architecture-testing
description: Write, run, migrate or review the mandatory EBENYRA architecture gate for service profiles, physical build modules, dependency direction, semantic packages, positive and controlled-negative fixtures, and equivalent checks for separately approved languages.
---

# architecture-testing

Read [architecture testing](../../../docs/engineering/architecture-testing.md),
[ADR-018](../../../docs/adr/ADR-018-architecture-patterns.md),
[ADR-026](../../../docs/adr/ADR-026-modular-service-architecture.md) and the
[profile registry](../../../docs/architecture/service-profiles.json).

1. Register every deployable and build module under its approved profile. Validate registry/cards,
   actual reactor/build descriptors, source roots and complete production class discovery.
   Tests must inspect current build artifacts, not installed or test classes.
2. For a migrated Rich service enforce physical module direction, effective/transitive dependencies,
   pure core, permitted domain-service dependencies, interface-only ports, inbound contract access,
   separate mapped persistence/message types, independent adapters, container-only wiring,
   semantic packages and no cross-service/shared-to-service dependency. Only the exact audited
   legacy Rich services may retain package-only layout temporarily. Keep non-Rich rules intact.
   Enforce ADR-027: allow ORM only in registered services' persistence adapters and container
   wiring; reject ORM in core/domain-service/inbound modules and in JDBC-only services. Use
   controlled-negative fixtures for both unauthorized imports and dependencies.
3. Preserve every specialized financial, recovery, schedule and transaction guard rule. Replace a
   legacy rule only with an approved, equally strict or stronger profile-aware rule. Add a fixture
   that intentionally breaks it and a compliant fixture in the same change; prove the former
   fails and the latter passes. Prevent vacuous checks, unregistered nested modules, placeholder
   types and stale build artifacts. Never freeze, ignore or exclude a violation.
4. Run `sh scripts/check-local.sh` and the applicable image/DR gate without filtering output or
   exit code. Record exact SHA and actual evidence. Independent review covers semantic invariants.

A separately approved non-Java runtime must use equivalent native module/import graph checks
and fixtures integrated into the same local gate. Do not adopt new tooling or GitHub Actions
implicitly. Rule changes require an ADR/standard update and independent review.
