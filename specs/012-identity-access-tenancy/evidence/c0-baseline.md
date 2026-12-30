# Baseline verified while preparing Spec 012

Date: 2026-12-29. Every line below was observed in this session by the command or file named. No gate or test was run
for this specification.

## Repository

| Check | Result | How |
| --- | --- | --- |
| Branch | `feat/spec-012-identity-access-tenancy`, clean at the start | `git status --short --branch` |
| HEAD, `main`, `origin/main` (local ref, not fetched) | `b7dae8515de9cab45b02f0fbe6dc29e128931153` | `git rev-parse` |
| Tree of HEAD | `a5903a63a785edc46b6a3050cfad284c693267cb` | `git rev-parse HEAD^{tree}` |
| Tree of `304a651a7e64c1b3dac1db1b357ebc838dd6108f` | `a5903a63a785edc46b6a3050cfad284c693267cb`, equal | `git rev-parse 304a651^{tree}` |

The squash commit of PR #12 therefore holds exactly the content that the gates ran on.

## Evidence that exists for that tree

| Claim given to this session | Found | Where |
| --- | --- | --- |
| Local Quality Gate passed | Yes: `local_rc=0`, `result=passed`, commit and tree as above | `.git/ebenyra-quality/evidence/304a651a7e64c1b3dac1db1b357ebc838dd6108f` |
| Image Gate passed | Yes: `image_rc=0`; "Image gate passed." | the same file; `.artifacts/spec011/final.log` line 29479 |
| 622 architecture tests | Yes: `Tests run: 622, Failures: 0, Errors: 0, Skipped: 0` | `.artifacts/spec011/final.log` line 6771 |
| 157 end-to-end tests | Yes: `Tests run: 157, Failures: 0, Errors: 0, Skipped: 0`. A further 438 integration tests ran in the same log and are not part of the 157 | the same log, lines 17856 and 17356 |
| Kafka disabled | The sandbox has a broker only when `deploy/compose.facts.yaml` is named; ADR-028 keeps it opt-in. The local gate starts a test broker of its own | `docs/adr/ADR-028-catalog-fact-transport.md`; `compose.yaml` |

Limits. The evidence file and the log are local and unkeyed: they detect damage, not forgery
(`docs/engineering/local-quality.md`, Limits). The evidence is for commit `304a651`, so the push hook will not accept
it for a later commit. The remote was not contacted, so `origin/main` is as of the last fetch.

## What Spec 011 leaves open that touches this slice

- S35 sessions stand for a workload credential, not a person, and are to be replaced by S02
  (`specs/011-odds-pricing-realtime/scope.md`, decision of 2026-12-27).
- One player credential stands for all players and one staff credential for all staff, so their rates, places and
  session limits are shared (`services/api-gateway/README.md`, `services/experience-query/README.md`).
- The staff ticker has no test of the loss of `trading:ticker` on an open socket
  (`specs/011-odds-pricing-realtime/remaining-gaps.md`).
- RB-15 (no service bounds a request body) is open and matters more for unauthenticated endpoints.
- After an S13 restore its main-line pointer can be behind S14. Unrelated to identity; stays registered.

Spec 002 tasks 002-foundation-01 and 03, the S03 part of 04, and F0-G01, G03 and G04 are open and are what this slice
addresses. S04, S05 and S32 remain outside it.
