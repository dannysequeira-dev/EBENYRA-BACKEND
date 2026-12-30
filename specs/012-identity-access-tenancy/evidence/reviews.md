# Independent reviews of the Spec 012 package

2026-12-29. Three read-only reviewers of this repository (`architect`, `security-reviewer`, `operator-reviewer`) read the first complete draft separately.
They are AI agents, not people outside the project. They reviewed documents and read code. **They ran nothing, and this is no approval of a gate.**

| Review | Blocker | High | Medium | Low |
| --- | --- | --- | --- | --- |
| Architecture (A) | 1 | 8 | 8 | 3 |
| Security (S) | 2 | 9 | 8 | 1 |
| Operator (O) | 2 | 9 | 5 | 1 |

57 findings, several of them the same defect seen by two or three reviewers.

## Dispositions

"Changed" means that the documents were corrected. "Decision" means that a proposal was written and the owner decides. "Open" means that the design does not solve it, and it is recorded.

| Finding | Subject | Result | Where |
| --- | --- | --- | --- |
| A-1 blocker | False dependency graph; nobody could tell S01 that a requester was still authorized | Changed: circle described (proposed, D012-4), question before the transaction | contracts README, delegated-context, plan |
| S-1 blocker, A-7 | A tenant could take over staff who also work for another tenant | Changed: staff subjects belong to the platform | identity, permissions, TH-27, A-STF-17 |
| S-2 blocker, O-9 | A thief with the mailbox undoes a lock; support could not lock | Changed: governed unlock only; support of a book may lock | identity, AUT-15, A-AUT-19 |
| O-1 blocker, S-9, A-10 | Protective trading actions needed the right to price, and failed in a suspended book | Changed: `trading:protect`, `trading:configure`, `board:withdraw` | permissions, AZ-16 |
| O-2 blocker, S-10, A-3 | Rules that follow another book became impossible | Changed: S13 asks for the source book; the rule of today kept | delegated-context, A-STF-19 |
| A-2 | A short outage would burn automatic instructions | Changed: three-valued answer | delegated-context, A-STF-12 |
| A-4 | Rollback of the gateway did not work as described | Changed: mode by route group, with the client, sandbox only | integration-workload, plan |
| A-5 | Difference of clocks counted once instead of twice | Changed: no tolerance at expiry; suspension limits added | ADR-010 part |
| A-6 | Checkpoints could not reach their exit | Changed: parts by checkpoint | acceptance-matrix |
| A-8, S-9 | Automatic prices went on in a suspended book | Changed: standing authority applies the state. Open offers lapse: open, G-23 | delegated-context, A-ORG-05 |
| A-9, S-13 | The sequence in contexts refused healthy requests and could be poisoned | Changed: removed from contexts; read from S02 directly | ADR-032, schema |
| S-3 | One operator could appoint both platform administrators | Changed and decision D012-14: two offline keys | ADR-032 |
| S-4 | Restore of the whole cluster not seen; detection wore off | Changed: chained digest, detection stays. **Open** for the whole cluster | ADR-032, RB-17 |
| S-5 | MFA could be avoided by a password alone | Changed | identity, AUT-16 |
| S-6 | Account prepared by an attacker before the person registers | Changed | identity, AUT-17 |
| S-7 | A lost domain exposed the sessions of a realm | Changed: session bound to host, ended at failure, hourly proof | tenancy-policy, gateway-realtime |
| S-8 | `OPERATOR_BOOKS` grew outside the rules | Changed | identity, permissions |
| S-11 | Limits could lock a person or other tenants out | Changed | identity |
| O-3 | Nothing could be taken off the board without S02 | Decision D012-22 | gateway-realtime, A-STF-20 |
| O-4 | Two people for each kick-off in model coverage | Decision D012-17 | scope |
| O-5, A-16 | Sign-out in the middle of a match, against a screen that never signs out. The two findings pull in opposite directions | Changed: background work does not count, renewal in place. Decision D012-7 and D012-23 | identity |
| O-6 | A company of two could block itself | Changed | permissions, ADR-032 |
| O-7 | Feed mapping lost its only access | Decision D012-17, now with S08 | scope, T531 |
| O-8 | Nobody on shift could stop a trader | Changed: restriction and Shift Lead | permissions, A-STF-21 |
| O-10 | Closed accounts reopened by the player | Changed: refused. Rule for return: open, G-21 | player-account |
| O-11 | Protective restrictions without owner and for one account only | Changed: classes and cases | player-account, PA-14 |
| O-12 | Automatic prices came back by themselves | Changed: `NEEDS_CONFIRMATION` | delegated-context |
| O-13 | Player rights in a suspended or closed book undefined | Changed: table. Balance view: open, G-22 | player-account |
| O-14 | A book could not be prepared | Changed | permissions, tenancy-policy |
| O-15 | Role templates not usable | Changed: exact names, uses and gives | permissions |
| O-16, S-19 | Families missing in the cutover; no order for a match day | Changed | plan, ADR-032, D012-18 |
| O-17 | More than eight books | Changed: several connections, notice | gateway-realtime |
| S-12 | Callback against cookie and origin rules | Changed: one named exception | gateway-realtime |
| S-14 | Escape from protection by erasure or second realm | Changed; person matching open | ADR-011 part, RB-18 |
| S-15 | Origin not carried with the ticket | Changed | gateway-realtime |
| S-16 | Verifiers without a path to the keys | Changed | plan |
| S-17 | Compromised gateway understated | Changed; passkey for critical actions is decision D012-20 | threat-model R-02, runbooks |
| S-18 | Controls without a test | Changed: rows added; one control removed (new network of an integration) because nothing implements it | acceptance-matrix |
| A-11 | Tenant scope did not fit `Scope` | Changed | delegated-context |
| A-12 | S02 had no source for policy values | Changed: in the directory | tenancy-policy |
| A-13 | Several ways to lose the last administrator | Changed | identity |
| A-14 | No lock order in S01 | Changed | tenancy-policy |
| A-15 | Decisions asked too late | Changed | scope, plan |
| A-17 | Recovery through an old, restored address | Changed | ADR-032 |
| A-18 | Repeated keys between people in S14 | Changed | delegated-context |
| A-19 | Evidence of ADR-027 missing | Changed | A-ORG-13, A-PLY-14 |
| A-20, S-20 | Small contradictions | Changed | several |

## Confirmed by reviewers in code

The findings F1, F2, F3 (named pairs), F6, F7, F8, F14 and F15 of the [inventory](c0-inventory.md); the profiles of S01 to S03; that the gateways are not on the financial networks. The security
reviewer found no proposed weakening of financial or recovery guarantees, judging by scope and topology and without reading ADR-020 to ADR-025 or the financial source.

## Recheck

The architecture and security reviewers read the corrected documents again. The operator reviewer did not. Of the findings above they judged **not fully resolved**: A-2, A-6, A-12, A-13, A-14, A-15; S-2, S-3, S-4, S-14.
They also found 24 defects that the corrections had brought in, 6 of them high (architecture 2 high, 8 medium, 2 low; security 4 high, 8 medium). The numbers AN and SN are theirs.

| Finding | Subject | Result |
| --- | --- | --- |
| AN-1 high | A silent S01 would have ended every automatic rule | `UNKNOWN` also when S02 lacks fresh data |
| AN-2 high | A denial could record a published price as failed | Four cases; what may have been sent is settled by S14 |
| SN-1 high | One person could withdraw the role of all administrators | Under the same guard, two people |
| SN-2 high, AN-8 | A shift lead could switch off administrators and officers | Book restrictions touch trading permissions only |
| SN-3 high | One platform administrator could force a reset of all tenants | A replacement needs both offline keys and no new epoch |
| SN-4 high | TOTP could be guessed from many sources | Hard limit by subject after a right first factor |
| AN-3 | Two rules for resumed instructions of people | They complete as admitted |
| AN-4 | Expired instructions counted as attempts | Not counted, new key |
| AN-5 | S13 cutover could not be carried out in the stated order | New order with a setting and a window |
| AN-6 | Errors in the table of parts | Corrected |
| AN-7, S-4 | Nobody built the detection of a restore; no epoch in it | T309, T401, T521; epoch stored |
| AN-9 | Three races in the lock order of S01 | Read again after the lock; bundles created with the parent |
| AN-10, AN-11, AN-12 | Future policies, early decisions, missing interfaces | Added |
| SN-5 | Support could lock many players | Limit, alert, quick reversal, check at S03 |
| SN-6, SN-7, SN-8 | Device cookie, renewal and activity not strict enough | Bound and limited; fixed by route |
| SN-9 | Takedown credential shared and without end | One for each tenant and holder, expiry, replaced after use |
| SN-10 | Old route mode held only by words | Refusal to start; entry removed with the checkpoint |
| SN-11 | Reset restored critical grants with one person | Two people |
| SN-12 | A resolver fault would sign out all brands | No answer is not a failed proof |
| S-2, S-3, S-14 | Copies of locks; keys that an operator could replace; erasure after closing | Copies in S01 and S03; keys in the image; erasure deferred |

The corrections of this table were read by nobody until the final review below. Still open by design are the cases marked "open" above, first of all the silent restore of the whole cluster (RB-17).

## Final review

Ordered by the owner after the corrections above. Three **new** reviewers of the same kinds, who had taken no part before, read the current files and the code. Again AI agents that ran nothing. Each said **not ready** at that point.

| Review | Blocker | High | Medium | Low |
| --- | --- | --- | --- | --- |
| Architecture (FA) | 0 | 6 | 8 | 6 |
| Security (FS) | 0 | 3 | 10 | 5 |
| Operator (FO) | 1 | 8 | 8 | 1 |

| Finding | Subject | Result | Where |
| --- | --- | --- | --- |
| FO-1 blocker | Events and markets belong to the tenant, the catalog gave them book scope | Changed: `TENANT`, Event Desk; choice in D012-20 | permissions, scope row 2, F8, A-STF-22 |
| FO-2 high, FA-5 high | Nobody has to write rules again; taking over had no contract | Changed: takeover in bulk; D012-18 rewritten | delegated-context, plan, A-STF-25 |
| FO-3 high, FA-2 high | Times in an outage not stated; limits ended at the check and not at the offer | Changed: table of times, alert, runbook | delegated-context, ADR-010, plan |
| FO-4 high, FA-3 high, FS-17 | Old priced work could go live hours later, or be burnt, or block people | Changed: waiting ends after 60 s, uncounted, new price | delegated-context, A-STF-12 |
| FO-5 high, FS-9 | Takedown credential could not be replaced as written | Changed: valid for the incident, staged digest; D012-22 | gateway-realtime, A-STF-20 |
| FO-6 high | Shift lead could not find the person | Changed: list, originator in the ticker | identity, gateway-realtime, A-STF-21 |
| FO-7 high, FS-10 | State of the subject missing in standing authority | Changed | delegated-context, A-STF-12, 09 |
| FO-8 high | Nobody could protect, close or open a case | Changed; D012-20 | permissions, player-account |
| FO-9 high, FA-17 | Existing obligations of a suspended book | Changed: lifecycle commands go on. Decision D012-13 | permissions, RB-16 |
| FS-1 high | One person could create both halves of a two-person action | Changed | permissions, A-STF-05 |
| FS-2 high, FO-14 | One administrator could remove the others; way out unclear | Changed | identity, permissions, ADR-032, A-STF-08, 18 |
| FS-3 high | Restore of S03 loses protections | **Open**, recorded: G-24, RB-18, R-14 | ADR-032, A-REC-04 |
| FA-1 high, FS-11, FA-7 | Limits did not say when the clock starts | Changed: `iat` before the first read, age by the asker's clock | ADR-010, delegated-context, A-STF-07, 23 |
| FA-4 high, FO-10 | S13 migration missed tables and would break a rollback | Changed | plan, A-STF-15 |
| FA-6 high | C1 depended on later decisions | Changed: verifier moved to C3; list of what C1 needs | plan, scope, tasks |
| FA-8, FA-9, FA-14 | Tail of people's instructions; families without end; side effects on rules | Stated; D012-23 | delegated-context, R-01, R-12 |
| FA-10, FA-11, FA-15, FA-20 | Table of parts, chain of S01, limits without test, columns of S10 and S12 | Changed | acceptance-matrix, tasks |
| FA-12 | Circle called "accepted" | Changed: proposed, with D012-4 | contracts README, ADR-030 |
| FA-13, FS-18 | Edge hook in a module of the financial services | Changed: own module; stop if not possible | gateway-realtime, ADR-031, T501 |
| FA-16, FA-18, FA-19 | Repeated calls of S13; restore of S13; bundles without parent | Changed; restore of S13 **open** (G-17) | delegated-context, tenancy-policy |
| FS-4 | Silent DNS extended a stolen domain | Changed | tenancy-policy, R-06, A-ORG-11 |
| FS-5, FS-6 | Detected restore not contained; copies of locks without way back | Changed | ADR-032, identity, A-REC-07, A-AUT-19 |
| FS-7 | Offline statements not bound; claim too strong | Changed; host **open** (R-13, RB-17) | ADR-032 |
| FS-8, FO-12 | Limit of codes was a lasting lock and counted right codes | Changed | identity, A-AUT-15 |
| FS-12 | Invitations outlived the inviter | Changed | identity, A-STF-11 |
| FS-13, FO-15 | Self-protection covers one account | Changed for new accounts; existing ones **open** (G-25) | player-account, A-PLY-08 |
| FS-14, FO-13 | Restrictions without limit | Changed | identity, A-STF-21 |
| FS-15, FS-16, FO-18 | Missing tests, alerts, tasks and states | Changed | acceptance-matrix, plan, permissions |
| FO-11, FO-16, FO-17 | Model cover without permission; unlocks; family under a manual price | Changed; D012-17, D012-20 | permissions, delegated-context |

### Second round, on the corrected text

30 findings: 4 high, 20 medium, 6 low. Security and operator said **not ready**, architecture **ready**. High: the platform could help to release a player (FS2-1, FO2-1), recovery administrators could appoint nobody (FS2-2), a trader with Event Desk could not be stopped at night (FO2-2). All 30 were then corrected or put to the owner.

### Third round, on the text as it stands

All three said **ready for an owner design decision**, and architecture that the decision set of C1 is exact. The text was not changed after this round, except for this record. The findings below are therefore **open**. No reviewer lets one block the owner decision.

| Finding | Open point | Settle in |
| --- | --- | --- |
| FS3-1 medium | Platform approval or a tenant recovery can still create protective officers, who can then release a player. Not named in D012-20 (c) or R-16 | Before C3; the owner should know it now |
| FS3-2 medium | The limit on platform locks slows the containment of a large incident; no command ends all staff sessions | C3 |
| FO3-1 medium | Other grants of a tenant recovery end as soon as two regular administrators exist, maybe during a match | C3 |
| FA3-1 medium | A family may not get its alternates back after a takeover, because the key of the recalculation is unchanged | C5 |
| FA3-2 medium, FO3-4 | A family with answer `UNKNOWN` inside another person's instruction is not defined | C5 |
| FO3-2, FO3-5 low | The limit counts acts and not people; the platform approver should ask an outside contact | C3 |
| FS3-3, FS3-5, FS3-6 low | Limits for disabling; REC-05 against the clearing of a false alarm; desk restriction and "usable administrator" | C3 |
| FS3-4, FO3-3 low | Compliance template has `case.decline`, which only the protective class may use | C4 |
| FA3-3 low | Who checks the book in a command under a `TENANT` context | C5b |
| FA3-4 low | 37 s and 57 s leave out the time of the answer | C7 |
| FA3-5 low | A-STF-10 is listed as complete in C3, but S03 and S11 come later | Before C3 closes |

All three confirmed in the first round: D012-1 to D012-23 are pending; RB-1 to RB-15 are neither closed nor weakened; no weakening of ADR-020 to ADR-025, which architecture and security read this time. No secret or personal data was found.
