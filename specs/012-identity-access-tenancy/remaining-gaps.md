# Spec 012 — Remaining gaps and release blockers

These stay open even if the whole spec is built as proposed.

## Release blockers

RB-1 to RB-15 in `docs/delivery/release-blockers.md` keep their state. This spec closes none of them now.

| Blocker | Effect of this spec, if built |
| --- | --- |
| RB-2 Custody of keys | Larger: the signing key of S02 needs the same answer |
| RB-7 Broker and producers | Untouched. New facts have the required form; Kafka stays off |
| RB-9 Redundancy and capacity | Larger: S02 must be redundant |
| RB-15 Limits of requests | Covered for three new services and two gateways only |
| **RB-16** | Financial services do not know book states, so a suspension stops no money movement, and no rule says which it should stop. What is owed (settlement, refunds, withdrawals already requested) must be kept apart from new outflows. The owner decides by reason of suspension (D012-13) and enters it in the register |
| **RB-17** | Production procedure for the security epoch: place of the floor, custody of the two bootstrap keys, verified images, separated access to the host, tested recovery times, and a witness or journal **outside the database cluster**. Without it a silent restore of the whole cluster is not seen |
| **RB-18** | A protection can be passed or lost: one person with two identities or two realms (G-08), a restore of S03 (G-24), other accounts after a self-protection (G-25). All three mandatory before any eligibility answer can be `PERMITTED` |

G3 and G6 remain without approval.

## Gaps

| Id | Gap | Owner of the answer |
| --- | --- | --- |
| G-01 | Primary sources not read (VG-1) | T003, before C1 |
| G-02 | Values are reasoned and not measured: lifetimes, hash cost, limits, load of S02 | C2, C5, C5a |
| G-03 | No legal advice on realms, retention, erasure and consent | Owner and counsel |
| G-04 | No delivery channel for messages; no real person can verify or recover | D012-10, S34 |
| G-05 | S04, S05, S18, S20 and S24 give no eligibility answer. Every commercial operation is denied | Later specs |
| G-06 | No passkeys for players, because brands have different domains | After a decision on a common sign-in domain |
| G-07 | Closing a book or account cannot confirm obligations | Specs of S21, S25 and S26 |
| G-08 | One person with two identities can hold two accounts in a book and pass a protection on the subject | S04, S05 |
| G-09 | Agent hierarchy has no owner service yet | Later spec (D012-19) |
| G-10 | Secrets that EBENYRA presents to partners have no store | ADR-016, S27, S30 |
| G-11 | Wallet, Transactions and Recovery Control know credentials and not people. Their two-principal rules prove two credentials | Separate approval, required by the request |
| G-12 | Transactions uses one token at Wallet and Ledger in the sandbox | The same |
| G-13 | A tenant cannot be restored alone | D012-9 |
| G-14 | S02 is a single instance in the sandbox | RB-9 |
| G-15 | Grants stay when their giver loses authority; only a review list exists | Owner, after use |
| G-16 | If D012-17 is refused: manual catalogue work and feed mapping keep the shared `operations` credential, and an author can approve their own model | D012-17 |
| G-17 | Databases of S08, S11, S12 and S13 have no restore drill. A restored S13 forgets stops, `NEEDS_CONFIRMATION` and takeovers since the backup, so a stopped rule can run again until its answer from S02 or a person stops it | Existing gap found in the inventory; larger with this spec |
| G-18 | A restored S13 pointer behind S14, and the other gaps of Spec 011 | [Spec 011](../011-odds-pricing-realtime/remaining-gaps.md) |
| G-19 | The frontend must change for cookies, scope header and new close codes | Frontend repository |
| G-20 | The scope rollout before activation is attested and not verified, and restarts the trading services of every book | A readiness interface and a dynamic source of scopes, later |
| G-21 | No rule says whether and when a player may return after closing the account. Until then only staff reopen | Owner, S05 |
| G-22 | A player cannot see balance, wagers or movements, in any state of a book, because no route to a financial service exists | Spec of the wallet view |
| G-23 | S01 does not withdraw open offers of a suspended book. They lapse by themselves, 60 s by default | Runbook; a command for a whole book with D012-22 |
| G-24 | A restore of S03 loses restrictions placed after the backup. A copy of protective restrictions outside S03 is missing | S05, before any `PERMITTED`; part of RB-18 |
| G-25 | Self-protection covers one account. No rule says whether it reaches the other accounts of the identity. Until then an officer is asked and new accounts open restricted | Owner, counsel, S05; part of RB-18 |
