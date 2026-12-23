# Spec 010 progress journal

## C0 — baseline (2026-12-23)

- Base `cc8d6dd`, branch `feat/spec-010-sports-events-markets`. Evidence: `c0-baseline.md`.
- Done: T001, T002, T004. T003 done as a review; its exit is open on finding F1.
- Commands: `RecoveryEpochBindingIT` against two guard mutants (both `rc=1`, as expected). Both gates run by the
  pre-commit hook for the local part only; the image gate was not run at C0.
- **Stopped before C1:** owner decision on F1 (fix first, or defer and proceed).
- Next exact task after the decision: T101 (register S06 `sports-catalog`), per the API sketch in `c0-baseline.md`.
