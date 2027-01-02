# Spec 012 — Owner mandate of 2026-12-30

Status: **approved by the owner** for development, the isolated sandbox and synthetic data only. This file records the
owner's written instruction in the owner's order. It does not authorize production, real money, G3 or G6, Kafka
activation or Spec 013.

Baseline: `b7dae8515de9cab45b02f0fbe6dc29e128931153`, tree `a5903a63a785edc46b6a3050cfad284c693267cb`, branch
`feat/spec-012-identity-access-tenancy`.

## Execution

- C0 to C7, with C5a and C5b, run continuously. A checkpoint proceeds when its exit criteria are met, without a further
  approval. C2b is deferred.
- Each checkpoint: approved tasks, tests, architecture checks, independent review, corrections and re-review, Local
  Quality Gate, Image Gate, recorded evidence, updated documents, one coherent local commit, evidence checked against it.
- Local commits are authorized. Push and merge are not.
- Stop only for a real material blocker: unresolved security-critical failure, financial or recovery regression, a
  mandatory validation with no authorized equivalent, or a needed architectural change far outside this scope.
- No partial acceptance row is reported as passed. No test is weakened and no gate output is filtered.

## Decisions

| Id | Decision | Text |
| --- | --- | --- |
| D012-1 | Approved | The suspension of functional expansion is lifted for Spec 012 only |
| D012-2 | Approved, refined | One player realm for each tenant. A book refers to exactly one realm of its tenant, immutable after first activation. More realms in a tenant need a later decision. No cross-tenant player identity. Staff identities are in one platform realm with separate grants by tenant and book |
| D012-3 | Approved | Spring Security components and established libraries: Argon2id, Google OIDC, TOTP, staff passkeys, strong staff MFA, secure recovery. Verify versions, compatibility, licence and security from primary sources. No own cryptography or protocol. A reviewed adjustment inside Java and Spring is allowed if it weakens nothing. Player passkeys deferred |
| D012-4 | Approved, corrected | Opaque browser handles, short signed audience-restricted contexts, independent workload authentication, F012-01. The S01/S02/S03 circle is approved only without recursive synchronous chains; each service starts without the others |
| D012-5 | Approved | Dedicated edge authentication in isolated modules. `ServiceAuthFilter` and financial authentication are not weakened or altered |
| D012-6 | Approved, corrected | Epochs, floors, closed mode, declared restore, chained digests, session invalidation, re-attestation. Financial recovery unchanged. An undeclared restore of the whole cluster stays a release blocker; an external witness is required before production |
| D012-7 | Approved as design targets | MUTATE 10 s, READ 30 s, staff idle 15 min, staff absolute 8 h, and the proposed freshness budgets as corrected. Targets, not measured guarantees. Exposure is not raised to pass a test |
| D012-8 | Approved for synthetic data | Classification and minimization. No legal retention period is invented. Real personal data stays blocked |
| D012-9 | Approved | Shared sandbox deployment, one database for each service, logical tenant isolation, composite keys, negative tests. Row-level security is evaluated from C1 for every tenant-owned table of S01, S02 and S03 and used where compatible; exceptions are documented. It never replaces application authorization |
| D012-10 | Approved | A port and a synthetic mailbox. No real provider |
| D012-11 | Deferred, approved | Opening an account creates and changes no wallet |
| D012-12 | Approved | Capital pool is an organizational reference only |
| D012-13 | Deferred, approved | RB-16. New activity is kept apart from existing obligations. No suspension or permission allows holding back funds. Financial services unchanged |
| D012-14 | Approved, refined | Offline authority keys for platform bootstrap and recovery. Four separate capabilities: emergency containment, temporary recovery administration, restoration of regular tenant administration, protective and regulatory authority. Restoring permanent tenant administration needs an independently verified tenant recovery authorization with scope, expiry, replay protection and an auditable statement (synthetic in the sandbox). Without it the tenant stays restricted. No permanent break-glass account. Recovery principals trade nothing and release nothing protective |
| D012-15 | Deferred, approved | Native clients are designed, not built |
| D012-16 | Approved | Anonymous browsing off by default, allowed only by book policy on public routes |
| D012-17 | Approved | C5b is built. Events, markets and catalogue stay tenant-wide and need Event Desk or Catalogue Editor. Book trading rights change no event. New or changed models need two people; extending coverage with an unchanged distribution and unchanged compatibility assumptions needs one |
| D012-18 | Approved | Bulk takeover keeps author, content, version, expiry, history and identity; the responsible person is stored apart |
| D012-19 | Approved | S03 owns player-to-agent assignments by book. Hierarchy, accounting, commissions and credit deferred |
| D012-20 | Approved, refined | Controlled catalogue with explicit names, no wildcards. A dismissed trader is contained by a Shift Lead, Tenant Administrator or platform security principal in their scopes. Reactivating a suspended book needs two tenant administrators. One protective officer never releases a player. No production book operates without independent protective officers and materialized protection authorities; synthetic activation is allowed. Event Desk is apart from Trader. Commercial, identity security, regulatory and responsible-gaming restrictions are separate. FS3-1 closed (F012-03) |
| D012-21 | Approved | One Google client for each tenant, exact callbacks, validated domains, synthetic in the sandbox |
| D012-22 | Approved | Takedown capability that works without S01 or S02: read the board, disable or withdraw. Never publish, reopen, price, grant, change identity or money. One tenant and book, named holder, bounded validity, audited, rotated after use |
| D012-23 | Approved | Rules and families continue after sign-out, revalidated within the freshness budget. A lost authorization stops future effects; unknown pauses without using up attempts. Rule expiry is kept |

## Mandatory corrections (C0)

F012-01 delegated mutation binding and replay; F012-02 suspension and publication fencing; F012-03 protective
authority; F012-04 immutable temporal policy history; F012-05 typed policy combination; F012-06 directory, cursor and
chain; F012-07 clock and freshness safety; F012-08 cross-tenant actor privacy; F012-09 every open review finding. The
resolutions are in [design-closure](design-closure.md).

## Global restrictions

No Kafka activation, real money, production credentials, real personal data, financial service redesign, weakening of
financial recovery, new runtime or database engine, hosted CI/CD, GitHub Actions, EBENYRA-FRONTEND change, unapproved
third-party infrastructure, unrelated changes, push, merge or Spec 013. Java 25, Spring Boot, Maven, PostgreSQL 18,
private databases, approved persistence profiles and boundaries are kept. Everything is in English.

## Amendment of 2027-01-01 (validation cadence and push)

- The owner authorizes pushing `feat/spec-012-identity-access-tenancy`, including later checkpoint commits.
- Intermediate commits and pushes may temporarily bypass the full Local Quality Gate and Image Gate
  (`--no-verify` for that one command). Targeted tests, compilation, formatting, the relevant architecture checks and
  independent reviews still run in each checkpoint.
- **Intermediate commits are implementation checkpoints, not validated release candidates.**
- Gate scripts, hooks, branch protections, acceptance criteria and security requirements are unchanged.
- No pull request, merge into `main`, force-push or deployment.
- After all checkpoints: complete reviews, every finding resolved, both full gates on the exact final candidate commit,
  all acceptance and regression checks, repeated until they pass, then the validated candidate and its evidence are pushed.
