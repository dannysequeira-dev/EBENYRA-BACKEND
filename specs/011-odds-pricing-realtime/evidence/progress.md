# Spec 011 progress journal

Status: **in progress**; RB-7 mechanism built under D011-15 ([c1-rb7.md](c1-rb7.md)). Logs: ignored `.artifacts/spec011/`.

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
- Owner amendment D011-15 authorized the financial RB-7 hardening; the stop above is lifted. T102 done
  ([closure](c1-rb7.md#closure-under-d011-15)): focused run exit 0, two independent reviews, findings addressed.
- Decision: a broker is proved in test scope at C1; the compose broker, relay wiring and first listener land with the
  first real consumer (S14, C4), as ADR-015 requires. T104 stays open until then.
- RB-7 committed as `3b33f32`, full local gate exit 0 (470 architecture, 438 financial, 57 catalog).
- T201 (S11) committed as `fa351cf`, full local gate exit 0 (486, 438, 60). The image gate has not run since the
  RB-7 and S11 changes. A gate count of executables in `ModuleGraphTest` moved from 8 to 9 with the new service.
- Resume point: T202 (register S12 as a modular rich service). Open before it in C1: T103 (version and gap guards,
  relay), T104 (broker ADR and test-scope proof), T105 (wire contracts); none is needed by C2 or C3.
- T202 (S12) built; focused catalog and architecture run exit 0 (`.artifacts/spec011/s12-focused.log`). Math and
  architecture review by `risk-reviewer` and `architect`, two rounds, development level only; they ran no tests.
  The last fixes (unoriented roles, refusal attribution, input checks) and their tests had no third review.
- Resume point: T203-T207 gaps as listed in `tasks.md`, then C3 (T301).

S08 sports-feed-adapter committed with open items listed under C3 in `tasks.md`. Resume: S13 trading-operations (T303), with T203-T207 and T103-T105 still open. Image gate not run since before RB-7.

Image gate passed with the S11, S12 and S08 images on the tree of 970d3e0 plus the scrape-target count fix in scripts/check-images.sh. Whether its restore steps cover the three new databases has not been checked (T601).

S13 first slice committed; resume: T304-T305 and S14 (T401), with T103-T105, T203-T207 and the S08 gaps still open.

Architect plan for T103/T104/T401-T403 (8 slices): slice 1 (S12 generation read) and slice 2 (S14 board) done. Next: slice 3, atomic publication of one generation, then suspend/resume/close, then ADR-028 and the relay.

Slice 3 (S14 atomic publication) reviewed GO. Open before a relay: facts lack validUntil, event and generation ids,
and EventBoardChanged lacks sporting status. Before S13 orchestrates publication: a concurrent duplicate command can
receive a conflict while the first attempt commits. Owner reads have no total deadline or size cap.
One gate run failed in QuarantineLiftAdmissionIT because the host entered standby during it; rerun unchanged.
