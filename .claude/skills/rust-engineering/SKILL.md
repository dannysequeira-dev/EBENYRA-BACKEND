---
name: rust-engineering
description: Use for approved Rust pricing/payoff kernels, numeric correctness, performance and Rust linting.
---

# rust-engineering

Conditional on benchmark and ADR. Safe Rust, checked exact arithmetic and rounding, deterministic inputs/outputs, Result errors; no unsafe without justification. Pin rust-toolchain and Cargo.lock; cargo fmt --check, cargo clippy --all-targets -- -D warnings, cargo test --locked, cargo audit. Property/golden tests and fuzz parsers. Risk and settlement share payoff semantics; no FFI without approval.
