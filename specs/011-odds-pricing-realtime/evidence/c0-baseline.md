# C0 — baseline, authority and go/no-go (2026-12-24)

## Result

**C1 admission to messaging: NO-GO.** RB-7 is open and cannot be closed without financial changes, which this scope
forbids. Spec 011 is **blocked**, not complete. Inventory, reviews and the separately approvable repair are in
[c1-rb7.md](c1-rb7.md).

## Approval

The owner supplied scoped approval by launching the execution prompt for revision 1, D011-1 to D011-14
(`specs/011-odds-pricing-realtime/scope.md`), on branch `feat/spec-011-odds-pricing-realtime`: local commits only.

## Baseline (T001)

| Check | Command | Observed |
| --- | --- | --- |
| Branch and base | `git rev-parse HEAD main origin/main` | all `e84cb3a009947deabb3b7116df23855ca9a008bb` |
| Tree at base | `git rev-parse HEAD^{tree}` | `00d539d6272e308bf10027cc3d8d6f13e23d4054` |
| PR #11 head tree | `git rev-parse 77b7b40^{tree}` | the same tree as the squash merge |
| PR #11 head gates | `.git/ebenyra-quality/evidence/77b7b4002f821cd533e70ebd090725efdd5304f5` | `local_rc=0`, `image_rc=0`, `result=passed`, same tree |
| Worktree at start | `git status --porcelain -uall` | only the untracked Spec 011 package |
| Hooks | `git config core.hooksPath` | `.githooks` |
| Containers at start | `docker ps` | none running |
| Resources | host and Docker | 17.9 GB host memory free; Docker VM 10.4 GB (gate minimum 8 GiB) |

The logs in `.artifacts/spec010/` name `c60d3c4`, an earlier commit than the PR head. The evidence file above is the one
that binds both gates to the merged tree. The full gates were not rerun to reconstruct it.

## Predecessor items that stay open

- RB-7 (this document) and RB-15 (no request or response size limit).
- Spec 009: the epoch-binding items were addressed (PR #10); `LIFT_NOT_STATED` retry behaviour, the optional database
  check of `lift_epoch` and the external-dependency limit of the architecture gate remain
  (`docs/delivery/release-blockers.md`, "Recovery items").
- G3 and G6 are pending. Source document 01 was not consulted; no pricing rule was derived from it.

## Task state

| Task | State |
| --- | --- |
| T001 | Done |
| T002 | Done for the authorities that decide C1: scope, spec, plan, tasks, events-and-recovery and pricing contracts, constitution, ADR-015, ADR-024 D3, release register, agent definitions, outbox code and migrations. Service cards of S08/S11/S12/S13/S14/S35 and gateway contracts are **not** read; they belong to C2 and later |
| T003 | Done: independent `architect` and `security-reviewer` sessions, static reading only |
| T004 | **Not done.** Only the design notes in c1-rb7.md. No ADR accepted, no broker version or digest selected or verified |
| T005 | Done: this file and [progress.md](progress.md) |

## Why no pure pricing code was written

D011-3 allows safe pure computation in a blocked run but does not require it. A Rich service is materialized only with
domain-core, domain-service **and** a container (`tests/architecture`, `Registry`), every registered service needs a
Spring Boot application, and an unregistered module fails the gate. The exact-odds mathematics therefore has no compliant
location without creating a placeholder S12 deployable or weakening the gate. Neither was done.
