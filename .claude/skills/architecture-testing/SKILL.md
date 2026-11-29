---
name: architecture-testing
description: Write, run and extend the mandatory ArchUnit architecture gate.
---

# architecture-testing

Read [architecture testing](../../../docs/engineering/architecture-testing.md) and
[ADR-018](../../../docs/adr/ADR-018-architecture-patterns.md).

## Procedure

1. Register every new deployable module in the architecture test module with its profile. The gate
   fails when a service on the classpath has no registration.
2. Rules import compiled production classes, never test classes.
3. A rule needs a controlled violation that it must report. Add the fixture and the negative test
   in the same change as the rule.
4. Run `sh scripts/check-local.sh` without filtering its output or exit code.

## Never

- Do not freeze, ignore or exclude a violation to make the gate pass. Fix the dependency.
- Do not create an empty package or placeholder class to satisfy a rule.
- Do not let a rule pass because it matched no class.

A change to a rule is an architecture change: update ADR-018 or the standard and request review.
