# ADR-010, part — Freshness of identity and authorization

Status: **accepted** for development and the synthetic sandbox by the owner on 2026-12-30 (D012-7; [mandate](../../specs/012-identity-access-tenancy/owner-mandate.md)). Not a G3 or G6 approval. All values are proposals chosen by reasoning, not by measurement. C5 and C5a
measure them.

## Statement

Revocation is not instantaneous. The point of authorization is the decision of S02. The point of admission is the arrival of the
request at the owner with a valid context. After a revocation commits, S02 makes no new positive decision, and what S02
already said expires.

**From what to what.** Each limit runs from the commit of the change at its owner to the last **admission** under the old state. It does not say when admitted work ends. It is a worst case and holds if three things hold. Tests cover the first two; the difference between clocks is an assumption that only an alert can watch:

1. `iat` is read before the first authoritative read, so no pause between reading and signing is added.
2. The age of a copy (directory, session check, standing answer) is counted by the monotonic clock of whoever **asked**, from the moment of sending. No difference between clocks enters.
3. Two clocks differ by at most 2 s. This is an **assumption** about operation, not something that the design enforces. A metric and an alert watch it. If a clock is slower by *d* > 2 s, the limits for contexts grow by *d* - 2 s.

| Limit | Sum |
| --- | --- |
| 12 s | context 10 + clocks 2. The time on the way is inside, because the owner checks expiry on arrival |
| 32 s | context 30 + clocks 2. The cache of 5 s is inside the life of the context |
| 17 s, 37 s | age of the directory 5 + the two above |
| 10 s, 15 s automatic | age of the answer 10, plus directory 5. One clock, nothing else |

The components are choices: 10 s and 30 s trade load on S02 against delay, and 5 s tolerates one failed read of the directory. Other values change the sums and nothing else (D012-7). A partition between an owner and S02 adds nothing, since the owner checks alone.

| What | Expected | Hard limit | Made of |
| --- | --- | --- | --- |
| A new decision at S02 after a grant, session or lock changes | next request | 0 s after commit | read in one transaction from its own rows |
| A mutation at an owner | below 1 s | 12 s | context 10 s + clock difference 2 s |
| A read through the gateway | 5 s | 32 s | cache 5 s; a context held by a faulty gateway 30 s + 2 s |
| Suspension of a book or tenant at S01, for changes | 3 s | 17 s | directory copy 5 s + 12 s |
| The same, for reads | 7 s | 37 s | 5 s + 32 s |
| Automatic pricing when the responsible person lost authority | 2 s | 10 s to the last guarded transaction of S13 | age of the answer. A call to S14 under way adds up to 11 s |
| Automatic pricing in a suspended book | 4 s | 15 s to the same point | 5 s + 10 s, the same call; open offers lapse by their validity, 60 s by default |
| Authority of the requester in a two-person change | next request | 10 s | age of the answer |
| A compromised signing key, after its removal | 60 s | 10 min | refresh of the key set |
| Realtime data | 5 s | 10 s at S35, 13 s at the client; public prices for players 30 s and 33 s | check 2 s, read 1 s, read deadline 3 s |
| An integration credential | next request | 12 s | as a mutation |
| A policy change | its start time | start + 5 s | |

The 2 s are the largest allowed difference between two clocks. The owner gives **no** further tolerance at the end of a context; with one, the difference would count twice. Larger
drift raises an alert. Lifetimes of sessions are in [identity](../../specs/012-identity-access-tenancy/contracts/identity.md#sessions).

An owner that commits money or a wager will ask again at commitment. No such owner is in this spec.

**What the limits do not cover.** A main-line move may run 40 s after admission. An instruction of a person that S13 resumes may be priced up to 5 minutes later and open an offer in a book that was suspended meanwhile, unless the book was taken off the board first
([lifetimes](../../specs/012-identity-access-tenancy/contracts/delegated-context.md#lifetimes)). An offer lives until its own validity ends.

## Scope of a revocation

- Removing a grant or a book: only that authority. The session continues.
- Ending sessions, lock, disable, recovery, change of a method: all sessions of the subject.
- A tenant administrator ends the authority of a person **in that tenant**, alone unless fewer than two administrators would remain. If the person is a staff subject with grants elsewhere,
  only platform staff may lock the subject.
- Suspension of a tenant or book: no session ends. The decision changes.

## Failure

| Missing | Effect |
| --- | --- |
| S02 | No new decision. Reads end after the cache, realtime after its limit. Automatic pricing pauses after 10 s; the last automatic offer lapses after about 70 s, or 310 s with the largest validity ([what the desk has to expect](../../specs/012-identity-access-tenancy/contracts/delegated-context.md#standing-authority)). Only the takedown credential at S14 can act (D012-22) |
| S01 | Decisions with a directory younger than 5 s continue, then everything with a tenant is denied. For automatic pricing the answer is `UNKNOWN`: it pauses and no rule is ended. Platform administration without a tenant and sign-out still work |
| S03 | Account permissions are denied; staff trading is unaffected |

S02 becomes the most critical service of the platform. It must run as more than one instance before production (RB-9). In
the sandbox one instance is accepted.

## Race

A revocation and a command that arrive together have one of two results: the decision came first and the command is
admitted and attributed, or the revocation came first and it is refused. A test must show that both occur and that nothing
else does. Nothing is undone.

## Amendment 2026-12-30 (owner mandate)

Values are design targets. Clock enforcement and the recovery bounds are those of design closure F012-07; publication of a suspended book is fenced by F012-02. Details: [design closure](../../specs/012-identity-access-tenancy/design-closure.md).
