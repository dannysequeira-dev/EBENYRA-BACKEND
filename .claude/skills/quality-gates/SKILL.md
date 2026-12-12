---
name: quality-gates
description: Configure and run lint, format, static analysis, tests, contract checks, scans and CI.
---

# quality-gates

Run sh scripts/check-local.sh. Configure pinned project-local linters before module completion: Java Spotless/Checkstyle/SpotBugs; Go gofmt/vet/golangci-lint; Rust fmt/clippy; C# dotnet format; SQLFluff; Spectral; Hadolint; secret/dependency scans. Run format, lint, build, unit/property, contract/integration, container scan and crash/concurrency tests. Fail new violations; no blanket suppression. Record commands, versions, exits and blockers. Future self-hosted pipeline reuses checks; GitHub Actions are prohibited.

## Local quality and self-hosted delivery
Owner decision 2026-11-28: no GitHub Actions, including self-hosted runners, and no hosted CI/CD. GitHub is source control/PR review only. Mandatory local Docker checks before commit, push, PR, merge and pull. Install repo hooks with scripts/install-hooks.sh; publish with scripts/push-checked.sh (it runs both gates first unless valid evidence for that exact commit exists; pre-push only verifies that evidence); use scripts/pull-checked.sh because Git has no native pre-pull hook. Future pipeline controller and executors must be self-hosted on EBENYRA infrastructure, to be selected later. See docs/engineering/local-quality.md.
