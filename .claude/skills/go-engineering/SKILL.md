---
name: go-engineering
description: Implement approved Go adapters/workers and Go quality checks.
---

# go-engineering

Conditional on measured need and ADR. Context deadlines, bounded goroutines, cancellation, graceful shutdown, OTel. Pin toolchain; gofmt, go vet, golangci-lint, go test -race, govulncheck. No floating-point money.

ADR-013 does not currently adopt this runtime. If a Rich DDD Go service is separately approved, apply ADR-026 with idiomatic internal packages, a container command, narrow interfaces, explicit constructors and enforced import graph tests.
