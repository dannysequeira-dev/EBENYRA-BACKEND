---
name: quality-gates
description: Configure and run lint, format, static analysis, tests, contract checks, scans and CI.
---

# quality-gates

Start docker compose run --rm lint. Configure pinned project-local linters before module completion: Java Spotless/Checkstyle/SpotBugs; Go gofmt/vet/golangci-lint; Rust fmt/clippy; C# dotnet format; SQLFluff; Spectral; Hadolint; secret/dependency scans. Run format, lint, build, unit/property, contract/integration, container scan and crash/concurrency tests. Fail new violations; no blanket suppression. Record commands, versions, exits and blockers. CI uses same checks.
