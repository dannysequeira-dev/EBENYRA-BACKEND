# ADR-032 — Recovery of identity, tenancy and accounts

Status: **accepted** for development and the synthetic sandbox by the owner on 2026-12-30 (D012-6, D012-14; [mandate](../../specs/012-identity-access-tenancy/owner-mandate.md)). Not a G3 or G6 approval. It adds a mechanism for S01, S02 and S03. It does not use, change or extend the financial
recovery of ADR-020 to ADR-025, its control plane, epoch or keys.

## Problem

A backup from an hour ago does not know what was revoked in that hour. After its restore a dismissed administrator is an administrator, a stolen
session lives and a suspended book is open. The restored database looks right to itself.

## Decision

1. **Security epoch.** Each of the three databases stores a number. The deployment configuration states a floor. A service whose number is below the floor
   starts in **closed mode**: health, metrics and governed recovery only. The operator who restores raises the floor first; the runbook makes this the
   first step, and the restore script refuses to run without it.
2. **Everything restored is distrusted**, because what was lost cannot be listed:

| Owner | On a new epoch |
| --- | --- |
| S02 | All sessions, refresh families, one-time tokens, challenges, tickets and pending invitations are void. Passwords, factors, links **and recovery addresses** made before the epoch need renewal. A player proves two things, the mailbox and a factor or recovery code; one who has only the mailbox goes through governed support, because the address itself may be an old one that was replaced after it was stolen. Staff need re-attestation. Every staff and integration grant is unconfirmed. Every integration credential is void. The signing key is replaced. What S01 and S03 know of locks, unlocks, disabled subjects and changed methods is [imported](../../specs/012-identity-access-tenancy/contracts/identity.md#subject-states) before anyone can recover. Standing authority answers `UNKNOWN` until a grant is attested or refused, so rules pause and do not end |
| S01 | Every active tenant and book counts as suspended until two people confirm it, together with its policies and domains. Pending change requests are void |
| S03 | Every account has `RECOVERY_HOLD`: reading only. It is released for a book by two people after reconciliation. **Restrictions placed after the backup, self-protection included, are lost and nobody can list them.** Releasing the hold is therefore a decision with incomplete knowledge, and the screen says so. A copy of protective restrictions outside S03 is a condition of any `PERMITTED` answer (G-24, RB-18). Accounts opened since are lost too; new numbers start behind a safe gap |
| S35 | Realtime sessions are void |

3. **First people: the governed bootstrap.** It creates two platform invitations, at the first start and again after a new epoch. It runs
   once for each epoch and needs signed statements of **two authority keys held offline by two different people**. Each statement names the environment, the deployment, the epoch, both invited people, an identifier and an expiry of at most 24 hours. The two
   public keys are **built into the released image**, not set in the configuration, which the host operator could change; a new pair is accepted only if both holders of the old pair signed it. If one
   key is lost, a new image that two people approve is needed; its procedure is part of RB-17. They are other keys than those of the financial recovery. This stops someone who can only change configuration. It does **not** stop someone with full control of the host, who can run another image, replace the signing key or write as owner of the
   database. Against that only verified images and separated access to the host help, and both are part of RB-17 (R-13).
   Raising the floor is a deployment that two people approve. The bootstrap raises an alert and is written to the audit and to an incident record outside the platform.
4. **Order on a match day.** First the takedown credential of S14 (which does not depend on S02), then two platform administrators, then for each tenant its administrators, then the traders of live
   books, then the rest. One attestation may cover a reviewed list of a tenant, shown with the date of each grant. The drill measures the time.
5. **Undeclared restore.** S02 numbers each security change (grants, restrictions, locks, methods, revocations; not sign-ins) and chains its digest with the one before. S01, S03 and S35 store
   the last (epoch, number, digest) that they read **directly from an authenticated status call**, never from a context. They ask S02 every 10 s (proposed) for the digest at their stored number. An authenticated, well-formed answer that
   says "unknown number" or gives another digest, **twice in a row**, means that S02 lost or replaced history, also when it has meanwhile passed that number. A timeout, a `503` or a restart means only that S02 is out of reach. The peer then refuses S02 until a declared
   recovery, and does not forget this by itself. It accepts a new chain only with a higher epoch that is also at least the floor in its own configuration. If the alarm is proven false (a defect, not a restore), a statement of both offline keys, bound as in point 3 and naming peer, number and digest, clears it without a new epoch. **Containment:** S01 then also stops answering S02's directory questions. So S02 can decide nothing with a tenant, and S13 and S14, which are no witnesses, receive no new context. If S01 had seen a later change, the last change under a revived grant is admitted about 37 s after S02 runs with old data (two questions 20, directory 5, context 12), and the last read after about 57 s (context 32).
   S02 does the same with the chain of the S01 directory: on a difference it denies everything with a tenant. The gateway keeps no state and is no witness.
6. **Reconciliation before opening.** Accounts whose subject or book is unknown, books whose realm is unknown, grants for unknown books: they stay closed and
   are listed. Nobody deletes or creates to make them match.

## What stays undetected

- An undeclared restore to a point after which no peer saw a change: the lost change was then seen by nobody but its author.
- **An undeclared restore of the whole nonfinancial cluster or its volume.** S01, S02, S03 and S35 live in it, so the witnesses go back together with S02. This is
  the likely case and not a rare one. The configuration keeps its floor, but the floor only helps if someone raises it.
- An unusual change made directly in a database by its owner role.

A witness in another failure domain closes the second; a journal of revocations there closes the first two and allows a gentler recovery. Either needs its own ADR, and one of them is a condition
of production (RB-17, proposed). ADR-023 describes the same limit for the financial anchor. That anchor is not reused here.

## Cost

One restore signs out everyone, makes players renew their sign-in and stops trading until administrators have attested the traders. For a platform with real customers this is
a serious outage. The alternatives are the journal, or accepting revived rights. The second is refused here.

For the sandbox the whole procedure is drilled with synthetic data. For production, key custody, the place of the floor, the separation of duties on the host
and tested times are open, and are release blockers.

## Loss of administrators

A tenant keeps one usable administrator by rule, but every two-person action needs two. When a tenant has **fewer than two**, none included, two platform staff can grant **two recovery administrators** for
that tenant, for at most 24 hours (proposed), visible in the tenant's audit. Their purpose is to appoint regular administrators; they approve each other's requests. By the same act the two platform staff may revoke the last administrator, if that person is the danger, and lift restrictions of
tenant scope. This one command may leave nobody but the recovery administrators. It cannot be used while two usable administrators exist; a tenant where both are hostile is a case for the subject lock.

**How it ends.** Nobody can normally give more than their own validity, so recovery administrators could never appoint a regular one. Therefore one exception: the two together, one requesting and one approving, may give the **Tenant Administrator template without an end to people other than themselves**. Everything else they give ends with their own grants. Their grants end when two
usable administrators exist, or at their time limit.

**This gives two platform staff the power to take over a tenant**: one locks administrators until fewer than two are left, then two start a recovery. It cannot be prevented here, only made visible (R-16). So the command needs a stated reason, every former administrator and a contact of the tenant outside the platform are notified, and locks of staff subjects are limited with an alert.
The owner names who can be reached at the platform at night, and how fast (D012-14).

If the platform itself has fewer than two, the two
offline keys authorize **one replacement administrator**. The statement has the same bindings as in point 3, and its identifier is used once. It may name platform subjects that are locked in the same transaction, since a hostile administrator could otherwise lock the replacement
at once. After a restore the mark of its use may be lost; the expiry of 24 hours and the epoch limit that. This needs no new epoch: otherwise one platform administrator could lock the other and so sign out every tenant.
Every lock of an administrator raises an alert. Before production there are at least three platform administrators.

## Amendment 2026-12-30 (owner mandate)

Restoring permanent tenant administration needs a statement of the tenant recovery authority (design closure, D012-14). The directory chain is F012-06, the bounds F012-07, the false-alarm rule F012-09 FS3-5. An external witness is required before production (RB-17). Details: [design closure](../../specs/012-identity-access-tenancy/design-closure.md).
