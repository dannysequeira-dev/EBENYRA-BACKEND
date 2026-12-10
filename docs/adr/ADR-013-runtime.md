# ADR-013 — Language, runtime and build toolchain

- Status: accepted (owner-approved technology direction)
- Date: 2026-11-28
- Owner: Danny Sequeira
- Affects: all materialized services and gateways

**Decision update (2026-12-10):** [ADR-027](ADR-027-service-persistence-strategy.md) supersedes
only the blanket no-ORM rule for the explicitly approved ORM-first services. All other Java
services retain JdbcClient where persistent; runtime, toolchain and other approved decisions
remain unchanged. The historical decision below is retained.

## Context

[Technology proposal](../delivery/technology.md) asks for one primary backend language, exact
supported pins and a recorded rationale. The owner approved the documented technology direction.

## Options

Java on a supported LTS with Spring Boot (proposed default), Go, Rust, C#/.NET.

## Evidence

Checked on 2026-11-28 against vendor endpoints:

| Item | Source | Finding |
|---|---|---|
| Java 25 | `api.adoptium.net/v3/info/available_releases` | latest LTS release line |
| Spring Boot 4.1.x | `api.spring.io/projects/spring-boot/generations` | OSS support until 2027-07-31; latest OSS patch 4.1.3 |
| Spring Boot 4.2.x | same | initial release dated 2026-11-30; not adopted yet |
| Library versions | Maven Central metadata and the 4.1.3 BOM | resolved versions are managed by the BOM |

**No comparative performance benchmark was run.** The proposal allows choosing on operational
simplicity when a benchmark is inconclusive; here the choice rests on that rule, the documented
default and ecosystem fit. No throughput, latency or cost claim is made.

## Decision

- Java 25 LTS and Spring Boot 4.1.3 (Spring MVC, virtual threads) for every service and gateway.
- Plain SQL through Spring `JdbcClient`; no ORM, so locking and write sets stay explicit.
- Maven multi-module build. The build runs in a digest-pinned `maven:3.9-eclipse-temurin-25`
  container; runtime images use a digest-pinned Eclipse Temurin 25 JRE.
- Quality gates: Spotless (palantir-java-format), Checkstyle (bans `float`/`double`), SpotBugs,
  `-Xlint` with warnings as errors, JUnit.
- Property tests are seeded generator tests on JUnit; no extra property-testing dependency.
- Rust, Go and C# are not adopted. A separate numeric kernel needs a new ADR with measurements.

Dependency integrity relies on exact version pins (parent and BOM) plus Maven strict checksums.
Maven has no lockfile; an offline mirror with verified signatures is an open item for G0.

## Consequences, risks and rollback

JVM memory footprint per service is higher than Go or Rust. Review pins before Spring Boot 4.1 OSS
support ends. Rollback for a version bump is reverting the pin commit; changing language would need
a superseding ADR and contract-compatible replacement of one service at a time.
