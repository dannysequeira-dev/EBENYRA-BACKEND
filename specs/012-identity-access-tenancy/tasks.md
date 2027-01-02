# Spec 012 — Tasks

Status: authorized by the [owner mandate](owner-mandate.md). A task is ticked only with recorded evidence. IDs of acceptance refer to
[acceptance-matrix.md](acceptance-matrix.md); a task proves the part of its checkpoint ([parts](acceptance-matrix.md#parts-by-checkpoint)).

## C0 — Approval and verification

- [x] T001 Record the owner's decisions of [scope](scope.md#pending-owner-decisions), each by its number and, where only a part is approved, by that part. Enter RB-16, RB-17 and RB-18 in the register if the owner agrees.
- [x] T002 Fetch the remote and confirm the baseline again.
- [x] T003 Read the sources of gap VG-1 and correct drafts that they contradict.
- [ ] T004 Confirm for the managed Spring version: Argon2 encoder and its library, OIDC client and JOSE without the servlet filter chain, passkey store as a port, algorithms of the JOSE library. Record licences.
- [ ] T005 Take a list of follow rules, lines and families by stored author in the sandbox.
- [ ] T006 Agree the changes for clients with the owner of the frontend contract.

C0 evidence: [c0-closure](evidence/c0-closure.md). T004 is proven with T201 in C2, T005 before the cutover in C5, and T006
stays open as gap G-19: the frontend owner cannot be asked from this repository.

## C1 — Tenancy and policy

- [x] T112 S01 side of the publication fence: usable-state version raised for every affected book, fence read for S14, reported states (F012-02, A-FNC-01).

- [x] T101 Move accepted ADR texts to `docs/adr`, only the approved parts, and update the register. Repeated in each checkpoint for the parts approved for it.
- [x] T102 Register S01: reactor, registry, module graph, database, image, sandbox, monitoring.
- [x] T104 Domain and schema of S01; check `btree_gist` against the approved image and roles.
- [x] T105 Correct the service cards and domain pages (names of facts, account as membership).
- [x] T106 Lifecycle, activation conditions, scope rollout, suspension, lock order; races (A-ORG-04, 05, 06, 09); evidence of ADR-027 (A-ORG-13).
- [x] T107 Key registry, resolution, history, two-person publication (A-ORG-07, 08, 10).
- [ ] T108 Domain proof with a synthetic resolver (A-ORG-11).
- [x] T109 Directory with ordered positions, chained digest and its call, and resolved policy values (A-ORG-12).
- [x] T110 Epoch, closed mode, backup and restore of S01.
- [ ] T111 Isolation tests (A-ORG-01, 02, 03), evidence, both gates.

C1 evidence: [c1](evidence/c1.md). Ticks cover the S01 part, A-ORG-04, 09 and 10 against a stub of S02, and are not
reviewed or accepted. T101 covers the ADRs added at C0. T108 and T111 stay open: see the open items of the evidence.

## C2 — Human identity

- [x] T201 Show that the chosen library parts work behind ports without a second security filter chain. Stop if not.
- [x] T202 Register S02; schema, roles, epoch, closed mode, backup and restore.
- [ ] T203 Subjects, login names, password with measured Argon2id cost and bounded capacity (A-AUT-01, 15).
- [ ] T204 Sessions, cookies, fixation, idle and absolute limits, global sign-out (A-AUT-10, 11, 16).
- [ ] T205 Verification and recovery with a synthetic mailbox; equal answers; no credential before verification; lock against recovery; notices (A-AUT-06, 14, 18, 19, 20).
- [x] T206 Synthetic OIDC provider; federated sign-in and its negatives (A-AUT-02 to 05, 09).
- [x] T207 Linking and unlinking (A-AUT-08).
- [x] T208 TOTP, recovery codes, staff passkeys, step-up (A-AUT-07, 17).
- [x] T209 Failures that are committed before the refusal (A-AUT-13).
- [ ] T210 Staff invitation, judged again at acceptance, and governed bootstrap and replacement with two keys and bound statements (A-STF-11, A-REC-09).
- [x] T211 Security review of the checkpoint; evidence, both gates.
- [ ] T220 (C2b, only with D012-15) Refresh families and their races (A-AUT-12).

## C3 — Authorization

- [ ] T311 Tenant recovery key and statements, the administration mark, bulk session revocation, actor and session references (D012-14, F012-08, A-REC-11, A-ACT-01).

- [ ] T103 Module `delegated-context` with vectors, positive and negative, and a measure of the difference between clocks (A-MCH-04); architecture rule that financial modules do not depend on it, with a violation fixture. Moved here from C1; the number is kept.
- [ ] T301 Catalog of permissions with attributes, imported from the names of the services.
- [ ] T302 Roles, grants, restrictions, expiry, access scopes (A-STF-02, 03, 13, 14).
- [ ] T303 Delegation limits, usable administrators, two-person changes, staff of several tenants, restrictions (A-STF-05, 06, 08, 09, 17, 18, 21).
- [ ] T304 Evaluation in the stated order, signing, public keys, rotation (A-MCH-03, 04, 09).
- [ ] T305 Race of revocation and command (A-STF-07).
- [ ] T306 Standing authority and session checks as interfaces.
- [ ] T307 S01 takes human commands; its temporary caller is removed; activation, races and publication again with the real S02 (A-STF-04, 10, A-ORG-04, 09, 10). Slice (c): built; not every race is repeated with the real S02 and no human path is deployable (`evidence/c3.md`).
- [ ] T309 Chain of security changes and its call in S02; in S01 the witness, the containment and the copy of staff security facts; in S02 the witness of the S01 chain, the import after a restore and the clearing of a false alarm (parts of A-REC-07, A-AUT-19). Slices (b) and (c): built; the import is not run against a restored S01 with a real S02.
- [ ] T310 Recovery of a tenant with fewer than two administrators or a hostile last one; approval by the platform, only for staff grants and staff restrictions, where no other approver exists (A-STF-08, 10, 18).
- [ ] T311a Before a real `InviterAuthority` adapter replaces the one that answers no: acceptance of a staff invitation checks the inviter **and** the approver, each active and with a second factor (`contracts/identity.md:144`). C2 asks only for the authority of the inviter.
- [ ] T308 Audit (A-OPS-01, 02); security review; evidence, both gates.

## C4 — Player account

- [x] T401 Register S03; schema, epoch, hold, witness of S02, copy of player security facts, backup and restore, gap in numbers; evaluation of row-level security.
- [x] T402 Joining, uniqueness, numbers (A-PLY-01, 02, 03); evidence of ADR-027 (A-PLY-14).
- [ ] T403 States, classes of restriction, closure, reopening, protective case, states of the book (A-PLY-05, 06, 10, 11, 15, 16).
- [x] T404 Eligibility with a synthetic authority as a separate process (A-PLY-08, 09).
- [x] T405 Staff search, masking, reveal (A-PLY-12). Account claim in contexts (A-PLY-04).
- [ ] T406 Evidence, both gates.

## C5 — Gateway

- [ ] T511 S14 fence and the two refusals; S13 handling of them; live-offer count; whole-book takedown on the normal route (F012-02, A-FNC-01).

- [ ] T501 Edge hook in its own module and architecture rule with a violation fixture. Show first that `infrastructure/platform` needs no change; if it does, stop and ask the owner.
- [ ] T502 Hosts, cookies, origin, scope header, header removal, route table with classes (A-PLY-07, A-AUT-16).
- [ ] T503 Exchange, cache, limits by tenant and book, errors, outage of S02 (A-OPS-07); one trader in several books end to end (A-STF-01).
- [ ] T504 S14 accepts contexts, `board:withdraw`, originator columns, keys by originator, takedown credential and command for a book (A-STF-20).
- [ ] T505 S35 reads accept contexts; anonymous reads by policy (A-PLY-13).
- [ ] T506 S13: contexts, `trading:protect` and `trading:configure`, originator, key bound to originator, three-valued standing authority for rules and families, end by `AUTHORITY_WAIT`, source book,
  suspension history, attribution to S10, S12 and S14 (A-ORG-05, A-STF-12, 15, 16, 19, 24).
- [ ] T509 Attribution columns in S10 and S12; S35 accepts `originatorRef`, then S13 writes it; the previous images of S13 and S35 on new rows (A-STF-15).
- [ ] T510 S13: list of standing work, takeover, setting for the window, families without a responsible person, alert "automatic pricing paused" with a receiver that reaches the desk; rehearsal of cutover and rollback (A-STF-25).
- [ ] T507 Sandbox with TLS at the edge, so that `Secure` and `__Host-` cookies are tested as they are used.
- [ ] T508 Module `tests/identity-e2e`; regression; measured load of S02; limits of reads with a context held back (A-STF-23); evidence, both gates.

## C5a — Realtime

- [ ] T521 S35: tickets for contexts, checks in batches, witness of S02, limits by age (A-RT-01, 02, 07, 08).
- [ ] T522 Live gateway: several books, notices, close codes, quotas at subscription (A-RT-03, 04, 05, 06, 10).
- [ ] T523 Contract version 1.1, reconnect tests (A-RT-09); measured revocation; evidence, both gates.

## C5b — Staff catalogue routes (only with D012-17)

- [ ] T531 S06, S07, S08 (mapping and health), S10, S12 accept contexts and record the originator; `TENANT` scope for S06, S07 and S10, with their reads of references (A-STF-22); keys by originator.
- [ ] T532 S11: author and approver are different people; `models:cover` extends an approved model with unchanged distribution, by one person (A-STF-22).
- [ ] T533 Routes, isolation tests, evidence, both gates.

## C6 — Integrations and workloads

- [ ] T601 Principals and credentials (A-MCH-01, 02, 05).
- [ ] T602 S08 binding of integration to provider (A-MCH-10).
- [ ] T603 One credential for each pair; gate check of shared digests (A-MCH-07).
- [ ] T604 Direct calls to every service with every wrong combination (A-MCH-06, 08); evidence, both gates.

## C7 — Recovery and closure

- [ ] T701 Joint drill of declared restore, with import of security facts and erasures applied again (A-REC-01 to 06, 08, 10).
- [ ] T702 Undeclared restore: detected cases and the documented others (A-REC-07).
- [ ] T703 Dashboards, alerts with tests, runbooks, refusals to start (A-OPS-03, 05, 06).
- [ ] T704 Show that every old caller and digest of the nonfinancial services was removed with its checkpoint and is refused. The caller `operations` of Reconciliation stays.
- [ ] T705 Request and answer limits of S01, S02, S03 and both gateways (A-OPS-04).
- [ ] T706 Independent architecture, security and operator reviews of code. Findings are fixed or accepted by the owner.
- [ ] T707 Full regression and both gates on the final clean commit (A-REG); close the spec with its gaps.
