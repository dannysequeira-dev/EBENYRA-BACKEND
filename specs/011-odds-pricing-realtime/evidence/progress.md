# Spec 011 progress journal

Status: **blocked** at RB-7 ([c1-rb7.md](c1-rb7.md)). Logs: ignored `.artifacts/spec011/`.

## 2026-12-24

- C0: baseline verified, RB-7 inventoried, two independent read-only reviews, both NO-GO
  ([c0-baseline.md](c0-baseline.md)). No authority or dependency changed; no broker or new service.
- C0 committed as `393c58e`; full local gate passed (469 architecture, 415 financial end-to-end, 55 catalog).
- T101 implemented, focused tests and review done ([c1-rb7.md](c1-rb7.md)). Committed with the hook.
- The first T101 commit attempt was refused by `FlywayHistoryTest` (468 of 469): `V2` was not recorded. It is now in this
  spec's `flyway-sha256.txt`, the way Spec 010 recorded its own, and the test reads that manifest too. Earlier manifests
  are unchanged. Architecture tests then passed, 469 of 469 (`arch-focused.log`). The review did not cover this edit.
- Next: both gates on the clean final HEAD; results are reported outside the commit (`.artifacts/spec011/`).
- **Stop: T102 needs an owner decision on the financial RB-7 slice.** T102 to T606 stay open, except that the final gates
  are run on what exists. This does not complete T605 or T606 for Spec 011.
