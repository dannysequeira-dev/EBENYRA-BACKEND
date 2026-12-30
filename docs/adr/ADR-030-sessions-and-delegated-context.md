# ADR-030 — Sessions outside, signed context inside

Status: **accepted** for development and the synthetic sandbox by the owner on 2026-12-30 (D012-4; [mandate](../../specs/012-identity-access-tenancy/owner-mandate.md)). Not a G3 or G6 approval. Wire contract: [delegated-context](../../specs/012-identity-access-tenancy/contracts/delegated-context.md).

## Options

| Option | Revocation | Cost of a request | Exposure | Verdict |
| --- | --- | --- | --- | --- |
| A. JWT held by the client | At expiry; a deny list brings the lookup back | None at S02 | Rights and structure readable at the client; theft lasts until expiry | Rejected |
| B. Opaque handle, every service asks S02 | At once | One call for each service | Handle spreads through the network; every service can replay it anywhere | Rejected |
| C. Opaque handle at the edge, short signed context for one service | 12 s at worst | One call at the gateway, less with a 5 s cache for reads | Handle stays at gateway and S02; a context works at one service, from one workload | **Proposed** |
| D. Gateway adds plain identity headers | Depends on the gateway | None | Whoever reaches a service can write them | Rejected |

C resembles token exchange (RFC 8693*, not opened: VG-1). It is an internal interface and claims no conformance.

## Decisions

1. Browser: one opaque handle in a host-bound cookie. It needs **no refresh token**: the session is checked at each request and can
   end at once, so rotation adds nothing. The API gateway is the backend for the browser.
2. Native clients: access handle and rotated refresh token with families, slice C2b, when such a client is approved (D012-15).
3. S02 is the only signer. The gateway holds no key and cannot create a context.
4. One audience and one presenter for each context. 30 s for reads and 10 s for changes.
5. A new module, `infrastructure/delegated-context`, verifies. `infrastructure/platform` is not changed for it, and Wallet, Ledger, Transactions,
   Reconciliation and Recovery Control do not depend on it. The gate holds that rule.
6. The person is an addition to the workload and never takes its name.
7. Work that continues later asks S02 for standing authority. "No" and "no answer" are different results.
8. A context has one scope. Whoever needs a second book for one command asks S02 for that book.
9. S01, S02 and S03 depend on each other in a [circle of services](../../specs/012-identity-access-tenancy/contracts/README.md#context-map), never of one request. This is proposed here and accepted only with this ADR.

## Load

Each change costs one evaluation; reads cost one for each session, route group and 5 s. For players reading public markets, that would make S02 the
bottleneck. Such reads may use the anonymous context of the book, shared by all, also for people who are signed in, because the answer is
the same. The real numbers are measured in C5. No capacity is claimed.

## Consequences

S02 unavailable means no signed-in work within seconds. This is chosen: the opposite is an unknown person with old rights. Its mitigation is
redundancy of S02, not longer lifetimes.

## Amendment 2026-12-30 (owner mandate)

Mutation contexts are bound to one operation, key and request hash (F012-01). The S01/S02/S03 circle is accepted only without recursive synchronous chains; each service starts without the others. Details: [design closure](../../specs/012-identity-access-tenancy/design-closure.md).
