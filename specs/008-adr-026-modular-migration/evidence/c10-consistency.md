# C10 (T10.7): documentation and project instruction consistency

Base: `70e7842` plus the uncommitted amendment. Documentation and project instructions only: no production code, POM,
test, gate rule or script is changed. User-global files (`C:\Users\Drica\.claude\*`) are not touched. Line numbers
below are those of `70e7842` before this change.

Source of truth read: `docs/architecture/service-profiles.json`, `tests/architecture` (`ModularRules`,
`ArchitectureRules`, `ModuleGraph`), `services/*/pom.xml` layout, the modular standard, `evidence/c10-*.md` and
`c9-acceptance.md`, and commits `4172b91`, `5099f89` and `70e7842`.

## 1. Contradictions found and fixed

| # | Location | Statement that was stale or contradictory | Resolution |
|---|---|---|---|
| 1 | `docs/engineering/architecture-testing.md:97` | Fenced rule said a fenced service neither calls nor references `UnitOfWork.required` or `run`; the gate (`ArchitectureRules.fencedServicesWriteOnlyAdmitted`, `4172b91`) is an allow list that also refuses `call` and any later entry point | Row rewritten to the allow list (`admitted`, `admittedWith`, `admittedCall`, `admittedRun`; `readOnly`, `snapshot`) |
| 2 | `docs/engineering/architecture-testing.md:167` | Limits listed `UnitOfWork.call` as an open gap; closed by `4172b91` | Gap removed; heading now says "Known gap" (one remains) |
| 3 | `docs/engineering/architecture-testing.md:119` | Inbound rule omitted permission names (`policies`) | Row updated |
| 4 | `docs/engineering/architecture-testing.md` (rules table) | No row for `ModularRules.applicationContractsHideTheCore` (`5099f89`) | Row added |
| 5 | `docs/engineering/architecture-testing.md:132` | Semantic-package row did not say the packages are matched exactly, nor list `policies` and `integration.guard` | Row rewritten from `ModularRules.semanticPackages` |
| 6 | `docs/engineering/modular-service-architecture.md:53` | Application row said "inbound ports and DTOs" and not `policies` or "nothing of the core" | Row updated |
| 7 | `docs/engineering/modular-service-architecture.md:70` against `:319` | Line 70 allowed optional Spring DI annotations in domain-service; line 319 and the gate (D008-7) allow none | Line 70 now says the repository is stricter (D008-7); ADR-026 text untouched |
| 8 | `docs/engineering/hexagonal-architecture.md:4` | Scope of the page was "profiles other than Rich DDD" without naming them or saying `adapter.in/out` and `application.port` do not apply to Rich services | Scope stated precisely: moderate or light, functional core, simplified CQRS, infrastructure-oriented; materialized only Reconciliation and Recovery Control; not Rich |
| 9 | `docs/architecture/README.md:14` | "The target is not yet implemented" | States that Wallet, Ledger and Transactions are modular on the spec 008 branch, pending owner review |
| 10 | `docs/delivery/claude-start.md:4` | "Stay in plan mode until the scoped migration spec, plan and tasks are approved" although spec 008 is approved and implemented | Reworded: spec 008 approved and implemented; further structural changes need their own spec; suspension of expansion unchanged |
| 11 | `docs/delivery/implementation-progress.md:6, 29, 44` | "Last updated 2026-12-14"; no C10 row; the `UnitOfWork.call` gap called open | Date, C10 row and the closure of the gap (links to c10 evidence); T10.9 gates noted as not yet run |
| 12 | `docs/delivery/architecture-migration.md:3` | Status said C0 to C9 only | Adds the C10 corrections of Amendment 1; date 2026-12-15 |
| 13 | `.claude/skills/architecture-testing/SKILL.md:19-20, 25` | "Only the exact audited legacy Rich services may retain package-only layout temporarily"; "legacy rule" | Rewritten to the implemented gate (no legacy allowance, exact semantic packages, contract-hides-core, inherited-dependency checks, admission allow list, parents) |
| 14 | `.claude/skills/service-architecture-migration/SKILL.md:18` and description | Described a pending migration with an "audited legacy allowlist" and a start order | Describes the completed migration and when to use the skill (future migration, new Rich service, layout/build/gate change) |
| 15 | `.claude/skills/ddd-hexagonal/SKILL.md:13, 34` | Called the hexagonal standard "legacy/non-Rich"; pointed to the migration skill for the existing layout migration | Hexagonal standard is for every non-Rich profile; no Rich package-only layout; migration skill only for future work; policies and DTO/core separation stated |
| 16 | `.claude/skills/java-spring/SKILL.md:16, 20` | "minimal optional DI annotations" in domain-service; "during the existing migration"; no parent model | No Spring in domain-service (D008-7), parent model (pure-parent, services/parent, adapters), allow list of `UnitOfWork` entry points |
| 17 | `.claude/agents/backend-implementer.md:12-14` | "migrate one reviewed checkpoint at a time" read as a pending migration | States that the Rich services are modular and no legacy layout exists; expansion stays suspended until the owner accepts |
| 18 | `specs/008-adr-026-modular-migration/plan.md:58, 70` | Plan listed parents "(pure, domain-service, adapter, container)" and a legacy allowance step | Status note added at the top: plan as approved; implemented parents and the allow-list rule described; plan body kept as the approved record |
| 19 | `services/reconciliation/README.md`, `services/recovery-control/README.md` | No code layout section, unlike the three Rich services | Short "Code layout" section: profile-native single module, hexagonal standard, not Rich |
| 20 | `specs/008-adr-026-modular-migration/tasks.md:98` | T10.7 open | Ticked, with a link to this file |

## 2. Contradictions found and left unchanged

| # | Location | Statement | Reason not changed |
|---|---|---|---|
| L1 | `CLAUDE.md:3` | "Phase 000 is documentation only" | Governance statement; the file says in the same sentence that the owner approved implementation scope. Reported for the owner. |
| L2 | `CLAUDE.md:16`, `docs/roadmap.md:6`, `docs/delivery/claude-start.md` | Functional expansion suspended | Governance; stays until the owner approves merge. No objectively stale fact was found in `CLAUDE.md`; the file is unchanged. |
| L3 | `README.md:6, 35` | "Phase 000 documentation" badge and link | Outside the architecture documents of this task and a branding asset; reported. |
| L4 | `docs/adr/ADR-026-modular-service-architecture.md:74` | "may use the legacy layout during migration" | Decision text of an ADR; it already carries a status note (2026-12-14) that the allowance is removed. |
| L5 | `docs/adr/ADR-006`, `ADR-018`, `ADR-020`, `ADR-024`, `ADR-026` | `libs/money`, `libs/platform` paths | Historical records; each has a path note. |
| L6 | `docs/delivery/architecture-migration.md` (from "Source of truth and scope") | Baseline wording, `libs/` and "current" | Labelled in the file itself as the record of the instructions before the migration. |
| L7 | `docs/delivery/implementation-progress.md:50` and `:1354` | "Next architecture checkpoint" of 2026-12-10; `libs/platform` | Historical checkpoints; the spec 008 entry states that it supersedes the "next" wording. |
| L8 | `specs/008-adr-026-modular-migration/evidence/c9-acceptance.md` | Nine deviations, including the closed `UnitOfWork.call` gap and receipt, DTO, package and parent items | Disposition is T10.8 and was excluded from this task. |
| L9 | `docs/architecture/service-profiles.json` `persistence_policy.implementation_status` | "ORM implementation pending" | Consistent with ADR-027 and with the gate; no ORM-first service is materialized. |
| L10 | `specs/008-adr-026-modular-migration/plan.md` body | "Current state (inventory at the baseline)", `libs/`, "legacy and target layouts" | Historical plan as approved; the new status note says so. |
| L11 | `docs/engineering/knowledge-graph.md` | none found | No stale fact; the privacy, optionality and local-only rules are unchanged. |
| L12 | `docs/engineering/architecture-testing.md` Limits | The module graph does not restrict external dependencies of dataaccess, messaging and integration | Still true in code (`ModuleGraph`); remains an open gap for the owner. |

ADR-026 against ADR-027: no contradiction. ADR-026 keeps persistence out of the structural migration and ADR-027
governs it; the registry (`persistence`, `persistence_policy`) and the gate (`RegistryTest` ORM-first pin) agree with
ADR-027.

Registry against the gate and the standard: the five materialized modular and profile-native entries match the POMs
and the standard; no discrepancy found.

## 3. Verification

| Check | Result |
|---|---|
| Markdown lint (`docker compose run --rm lint`, then `docker compose down`) | 0 issues in 193 files |
| `git diff --check` | exit 0 |

No test or gate was run: both gates on the exact final commit are T10.9.
