---
name: rust-engineering
description: Implement approved Rust numeric kernels and Rust quality checks.
---

# rust-engineering

Conditional on benchmark and ADR. Safe Rust, checked exact arithmetic, deterministic outputs, no unjustified unsafe. Pin toolchain/lockfile; cargo fmt --check, clippy -D warnings, cargo test --locked, cargo audit. Property/golden/fuzz tests.

ADR-013 does not currently adopt this runtime. If a Rich DDD Rust service is separately approved, use ADR-026 Cargo workspace/crate boundaries, traits and explicit wiring; enforce the Cargo dependency graph with positive and controlled-negative architecture tests.
