# Delegated context — proposed contract, version 1

A statement signed by S02: *for the next few seconds, workload W may ask service S to use permissions P in scope C for
person X*. Schema of the claims: [delegated-context.v1.schema.json](delegated-context.v1.schema.json). Decision:
[ADR-030](../adr-proposals/ADR-030-sessions-and-delegated-context.md).

## On the wire

| Header | Content |
| --- | --- |
| `Authorization: Bearer ...` | The workload credential of the caller, exactly as today |
| `Ebenyra-Delegated-Context` | One compact JWS, at most 4 KiB |

The workload credential proves who is calling. The context proves for whom and for what. Neither is enough alone at a
delegating caller.

Signature: ES256 is proposed, `typ` is `ebenyra-context+jwt`, `kid` names the key. Verifiers accept exactly that
algorithm and type. Ed25519 was considered because the repository already verifies it with the JDK; the JOSE library
that Spring manages is believed to need another dependency for it. That belief is to be checked in C0.

## Verification by the owner

In this order; any failure is `401 UNAUTHENTICATED` before a use case runs, except where stated:

1. `ServiceAuthFilter` authenticated the workload.
2. The workload is configured as **delegating** in this service. A delegating caller without a context is refused. A
   caller that is not delegating and sends one is refused. Two such headers are refused.
3. Signature, type, algorithm, key, `iss`; `aud` equals this service, and is a single value; `ver` is known.
4. `presenter` equals the name of the workload.
5. `iat` is the time at S02 **before** it read the first grant ([evaluation](identity.md#evaluation)), not the time of signing. It is at most 2 s ahead of the owner's clock. The owner's clock is before `exp`, **without tolerance**. `exp - iat` is
   at most the limit of the class. Clocks may differ by 2 s, so a context lives at most 12 s or 32 s of real time.
7a. For `MUTATE`: `operation`, `requestHash` and `operationKey` equal what the owner computes from the request.
6. `epoch` equals the epoch that S02 states with its key set, and is not below the configured floor. An owner never learns
   an epoch from a context: a forged high value must not turn it against the real S02.
7. Permissions used = context ∩ configured ceiling of that workload. Scope = the scope of the context only.

The body or the query may name tenant and book, as the contracts of today do. They must equal the scope of the
context, otherwise `403 FORBIDDEN`. `Scope` and `Caller.scope(...)` know books only. The new module therefore has a scope
type with three kinds and one comparison for each; an owner of tenant data (S01, S06, S07, S10) compares the tenant and asks for no
book. Commands of S07 and S10 name a book today, and these services use it when they read references at S06 and S07. Under a `TENANT` context that book is only the scope of those reads, which the service makes as a workload: it must belong to the tenant of the context, and it gives the person nothing.

The use case receives an `Actor` with the workload name as today, and beside it an `Originator` (kind, subject,
decision identifier, grant version). Checks by workload name keep working. History stores both.

## Lifetimes

| Class | Lifetime | Reuse |
| --- | --- | --- |
| `READ` | 30 s | The gateway may reuse it for 5 s for the same session, target, permissions and scope |
| `MUTATE` | 10 s | One request, never cached |

The owner checks expiry when the request arrives. That is the admission point. Work that was admitted may
finish later: a move of a main line takes up to 40 s, and an instruction of a person that S13 has to resume may be priced up to 5 minutes later. It can then open an offer in a book that was suspended
meanwhile, because S14 knows no state of books. Taking the book off the board stops it, since that changes the revision which the instruction names. Revocation stops what was not yet admitted and undoes nothing.

A `MUTATE` context is bound to one operation, key and request
([F012-01](../design-closure.md#f012-01-delegated-mutation-binding)); the owner verifies all three. A repeat inside its
life is the same operation and the durable receipt answers it. `jti` is for audit; no single use is claimed.

## What it is not

- Not a token for clients. It never leaves the internal network and is never logged.
- Not eligibility, and not proof that a business operation is allowed.
- Not forwardable. S13 cannot use it at S14, because audience and presenter do not match.

## Work that continues later

```mermaid
sequenceDiagram
  participant G as API gateway
  participant I as S02
  participant T as S13
  participant P as S14
  G->>I: evaluate(session, S13, trading:instruct, optional trading:publish, book)
  I-->>G: context (10 s, presenter api-gateway, aud S13)
  G->>T: instruction + workload token + context
  T->>T: verify, compare scope, store instruction with originator
  T-->>G: receipt
  T->>P: publish with S13's own credential, attribution {originator, instructionId}
  P->>P: authorize S13 as a workload, store attribution, never judge by it
```

Attribution is a statement of S13, trusted as far as S13 is. S14 shows it as "stated by S13". The fields are
`originatorKind`, `originatorRef` and `instructionId`; `originatorRef` is the opaque subject identifier. It is the tenant-scoped actor reference of [F012-08](../design-closure.md#f012-08-tenant-actor-references). It never reaches a player channel.

### Standing authority

`POST /internal/v1/identity/standing-authority` answers, for a subject, permissions and scopes: `AUTHORIZED`, or `DENIED`
with a reason code, or `UNKNOWN`. It needs no session: people sign out and their rules go on (D012-23). It applies all of these:

| Checked | Result if not met |
| --- | --- |
| Subject is `ACTIVE` with MFA; `LOCKED` or `DISABLED` | `DENIED` |
| Grants in force minus restrictions cover permissions and scope | `DENIED` |
| Grant unconfirmed after a factor reset | `DENIED` |
| Usable state of tenant, operator and book allows it | `DENIED` |
| Subject in `RECOVERY_HOLD`, or grant not yet attested after a declared restore | `UNKNOWN` until it is attested or refused |
| Directory too old because S01 is silent; S02 in closed mode; no answer | `UNKNOWN` |

`DENIED` is a decision on fresh data only. For a two-person change `UNKNOWN` refuses like `DENIED`.

Follow rules and derivative families act much later for the person who is **responsible** for them: the author, or whoever [took them over](#taking-over-rules-and-families) last. S13 asks before each rule or family and again
before each guarded transaction, not once for a pass: a pass lasts up to 30 s and would outlive the answer. `FollowGuard`
checks inside its transaction that an answer exists that S13 **asked for** at most 10 s ago by its own clock. Its yes-or-no
predicate becomes three-valued. An instruction that a person gave was admitted with a context; it completes without this
question, also when it is resumed (AZ-13). S13 distinguishes them by the type of instruction, as today.

| Answer | Rule or family | Its instruction, not yet priced | Priced, certainly never sent | Possibly sent, and every recalculation |
| --- | --- | --- | --- | --- |
| `AUTHORIZED` | goes on | goes on | goes on | goes on |
| `UNKNOWN` | waits | waits, at most 60 s | waits, at most 60 s, not marked as sent | withdrawn at S14 after 60 s, settled by S14's answer |
| `DENIED` | `NEEDS_CONFIRMATION` | rejected | settled as failed | withdrawn at S14 and settled by S14's answer, as today |

**Waiting has an end.** An automatic instruction that waited 60 s (proposed) in `UNKNOWN` ends with the stored cause `AUTHORITY_WAIT`. Nothing old may go live after a long outage: a price of S12 can be valid for up to a day. S13
also ends it at once if a person gives an instruction for the same event, so that automatic work does not block people. Both happen under the same lock as sending; if it may have been sent, S14 is asked first. S14's withdrawal needs no S02.

**An end by `AUTHORITY_WAIT` costs nothing.** It is no counted attempt of a family. A follow instruction that ended so is left out of the used inputs (`FollowStore.used`), otherwise the same input would never be
asked again. When `AUTHORIZED` returns, S13 asks for a **new** price from the inputs of that moment under a new attempt key. Today a main price that S12 holds but that was never published stops the recalculation of a family, "for its trader to decide". If only such an ended recalculation made that price, it must not stop the next one. A main price that has **lapsed** stays with its trader, as today. An instruction rejected because its responsible person was `DENIED` is left out of the used inputs in the same way. The present limit of 5 minutes for unpriced instructions of people stays.

This matters because of how S13 works today: a refused instruction is final, its key is derived from its inputs, and a
family stops after three refusals. A plain "no" during a short outage would burn prices until the source moves again.

**What the desk has to expect in an outage.** Times from the moment S02 falls silent, or for S01 and a suspended book:

| | S02 silent | S01 silent, or book suspended |
| --- | --- | --- |
| Last guarded transaction of S13 passes | 10 s | 15 s |
| Call to S14 already under way | up to 11 s more, and S14 may finish it later | the same |
| Last automatic offer lapses, 60 s validity | about 70 s, 81 s with a slow call | about 75 s, 86 s with a slow call |
| The same with the largest validity of 5 minutes | about 310 s, 321 s with a slow call | about 315 s, 326 s with a slow call |

"Slow call" is a typical bad case and no limit: if S14 finishes a call just before S13 withdraws it, an offer can lapse about 135 s after the silence began, with 60 s validity.

Until then old prices are live and people cannot change them through the gateway. S13 raises the urgent alert "automatic pricing paused" for work in `UNKNOWN` only. What waits in `NEEDS_CONFIRMATION` is reported apart, for active books and unfinished events, or one dismissed trader would keep the alert ringing. The ticker goes dark as well, so the alert must reach the desk by another way: today no
receiver of alerts exists, and one is a condition for the end of C5. The desk
decides whether to take the book down (D012-22). Afterwards rules that had ended by waiting go on by themselves, and families too if their main price has not lapsed. An offer that **lapsed** comes back only with new input, as today, and prices set by hand have to be given again.

After a suspension of a book, rules that belong to it, **and rules of other books that follow it**, need confirmation. Open offers lapse. S01 withdraws nothing; the runbook of a suspension therefore begins with
taking the book off the board.

### Taking over rules and families

Rewriting a rule by hand risks its meaning, and assigning it to a person by script invents an author. So neither is needed. A trader **takes over** existing rules and families after reviewing them. This serves the
[cutover](../plan.md#migration-of-existing-services), `NEEDS_CONFIRMATION`, the handover of a shift and the departure of a colleague.

- `GET .../trading/standing-work?book=&responsible=&state=` lists rules and families with content, version, digest, author, responsible person, state and expiry. Needs `trading:read`.
- `POST .../trading/responsibilities` takes at most 100 items, each with key, expected version, digest and expected last record, and one reason. Needs `trading:instruct` and `trading:publish` in the book **and in the source book** of a rule that follows.
  Each item has its own result and transaction. A changed version or digest, or a takeover by someone else meanwhile, refuses that item only.
- S13 appends to the new table `trading_responsibility`: key, version, digest, sequence, person, decision identifier, reason, time; and the entries `CONFIRMATION_NEEDED` with their cause. The rule or family itself is **not** touched: same key, version, content, history and author, no recalculation,
  and no longer expiry. An expired or stopped one cannot be taken over.
- Histories show both: "written by", which stays, and "responsible since". New instructions name the responsible person as originator. A new version of a rule starts with its writer as responsible.
- The person who takes over is the one who calls. Nobody can do it for someone else.
- An answer of S02 is bound to the person and to the last responsibility record. A late `DENIED` about the former person does not touch the rule of the new one.
- **Takeover gives back authority, not prices.** Instructions that were rejected for lack of authority are asked again. An offer that lapsed for another reason comes back only with new input or a price by hand. The answer lists the rules and families without a live offer.

**A family in `NEEDS_CONFIRMATION` or stopped counts as a family without lines, in every instruction that expands it**, whether the main price comes from a person or from the follow rule of someone else. The main price goes on and is not refused as an incomplete family; S14 withdraws the alternates that the new generation no longer has. The answer names the family.
For a **stopped** rule or family no authority is asked at all, because taking its lines away is protective. So a Risk Manager with `trading:protect` alone can stop one family without holding up the others of the event.

### A rule that follows another book

A rule in book A2 may follow a price of book A1 of the same tenant (Spec 011). A context has one scope, the target A2.
Before it stores the rule, S13 asks `standing-authority` for the author in A1 as well, outside the transaction. It keeps
the rule of today: the author needs `trading:instruct` and `trading:publish` in **both** books. Reading alone in the
source book would be a loosening, which only the owner can choose (D012-20). Without a fresh positive answer the command
is refused.

### Two-person changes

The approver has a context. The requester has none: they acted earlier, maybe days ago. The owner of the change (S01,
S03, S11) asks `standing-authority` about the requester before its transaction, stores decision identifier and time, and
checks inside that the answer is not older than 10 s. S02 does the same in its own database. Without S02 nothing is
executed.

### Idempotency

Keys of S13 and S14 are unique by tenant and book, and the hash has no actor. With people behind them, a second trader
could meet the receipt of the first. S13, S14 and each service of C5b answer a repeated key only to the same originator,
and `IDEMPOTENCY_CONFLICT` otherwise. This holds for callers that **delegate**. For S13's own repeated calls S14 does not compare the attribution, because S13 would read a conflict as "not available" and keep the event
blocked; S13 sends the attribution that it stored with the instruction.

## Keys

S02 publishes public keys and its present epoch at `GET /internal/v1/identity/jwks` to authenticated workloads. Every
verifier needs a network path to it, reads it at start and every 60 s, and once more, at most every 5 s, when a key is
unknown. A service starts without S02 and refuses contexts until it has keys. It keeps the last set for at most 10
minutes without an answer. Rotation: publish the new key, wait two refresh periods, sign with it, and remove the old one
after the longest lifetime. A compromised key is removed at once; owners stop accepting it within 60 s, or in 10 minutes
if they cannot reach S02, so the runbook isolates or restarts those. In the sandbox the private key is a mounted file.
Production custody is open (RB-2 describes the same problem for recovery keys).

## Compatibility

Adding an optional claim keeps `ver`, and a verifier ignores claims that it does not know. A claim that must not be
ignored needs a new `ver`, which verifiers refuse until they know it. Verifiers accept a new version before S02 issues it.
