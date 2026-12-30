# API gateway and realtime — proposed contract

Mutating routes are bound by [F012-01](../design-closure.md#f012-01-delegated-mutation-binding); publication of a suspended
book is fenced by [F012-02](../design-closure.md#f012-02-publication-fence).

## Trust boundaries

```mermaid
flowchart TB
  subgraph Internet
    BP[Player browser]
    BS[Staff browser]
    IP[Integration backend]
  end
  subgraph Edge
    GW[API gateway]
    WS[WebSocket gateway]
  end
  subgraph Internal["Internal network: reachable is not trusted"]
    S02 --- S01
    S02 --- S03
    OW[Owners S08 S13 S14 S35]
  end
  subgraph Finance["Financial and recovery network: unchanged"]
    FIN[S24 S25 S28 S29 recovery-control]
  end
  BP -->|TB1 cookie, origin| GW
  BS -->|TB1 cookie, origin, other host| GW
  IP -->|TB2 credential| GW
  BP -->|TB1 ticket| WS
  BS -->|TB1 ticket| WS
  GW -->|TB3 workload token| S02
  GW -->|TB3 workload token + context| OW
  WS -->|TB3 workload token| OW
  OW -.->|no path in this spec| FIN
```

## Edge authentication

`ServiceAuthFilter` treats every request as a workload. The gateway needs people at its door, so there is
one more mechanism: an edge authentication hook that only the API gateway may declare, held by an architecture rule
with a violation fixture, as `SelfAuthenticatedPath` is held today (D012-5). It lives in a module of its own, `infrastructure/edge-authentication`, because the financial services link
`infrastructure/platform`. That module registers the filter for every service (`PlatformAutoConfiguration.java:33`). Whether the gateway can replace it without any change there is the first question of T501; if not, the
work stops for a named approval, since it would be rebuilt into financial services. The hook does not exempt paths. Each route of
the table states how it is authenticated, and a path without a route is `404`.

| Audience | Host | Credential | Tenant and book |
| --- | --- | --- | --- |
| `/player/**` | Verified domain of a brand, or a tenant portal | Cookie `__Host-ebenyra-player` | From the host. In a portal, the header `Ebenyra-Scope` chooses among the books of that tenant |
| `/staff/**` | Fixed staff host of the platform | Cookie `__Host-ebenyra-staff` | From the header `Ebenyra-Scope` |
| `/partner/**` | Fixed partner host | `Authorization: Bearer` integration credential | From the grants of the integration and the header |

`Ebenyra-Scope` is `platform`, `tenant/<uuid>` or `tenant/<uuid>/book/<uuid>`. It is a request and no evidence: S02
decides whether the principal may act there. It is always required for staff, also for a person with one book, so that
no default can send a command to the wrong book. If the query names tenant and book too, as current routes do, they must
be equal.

Cookies: `Secure`, `HttpOnly`, `SameSite=Strict`, path `/`, no domain. The pre-login cookie of a provider sign-in is
`Lax`, lives 10 minutes and holds no session. In the sandbox without TLS a browser may refuse `__Host-` cookies;
the test client sets them explicitly, and a TLS sandbox is a task (T507).

A change from a browser needs three things: the cookie, an `Origin` equal to the host, and the header
`Ebenyra-Request: 1`, which a form of another site cannot send. There is no cross-origin access. Sign-in, registration and
recovery have no session cookie yet and need the other two; without them a page could sign a person in as someone else.

**One named exception: the callback of a provider.** It is a navigation from another site by `GET`, so it has no `Origin`, no custom header, and a
`Strict` cookie is not sent. It is protected by the single-use state and the pre-login cookie instead. It parses only its own query, which is never logged
or traced (the general query rule of the gateway refuses characters that a provider may send). It answers with a small static page of the same host, whose next
request carries the new `Strict` cookie. For linking, S02 checks again that the session stored with the state still lives and was authenticated recently.
The session cookie is not weakened to `Lax`.

A player session belongs to the domain binding where it was opened. S02 refuses its handle at any other host, and ends it when that binding is no longer
verified. A player of two brands signs in at each.

## One request

1. Bound the connection, header and source rate. Resolve the host. Match method and path to a route.
2. Remove `Forwarded`, `X-Forwarded-*`, `Ebenyra-Delegated-Context` and any other `Ebenyra-*` header that is not
   expected on the route. The source is the address of the connection, or the one stated by a proxy that is configured as trusted. The gateway passes it to S02
   as a field of its own authenticated call.
3. Take the credential of that audience only. A staff cookie on a player host is ignored.
4. Take a place (by principal, book, tenant, upstream, total) before the body is read. Before S02 has
   answered, the source is what is counted.
5. Ask S02. For reads, use the cached answer if it is at most 5 s old.
6. Send the request with the gateway's credential for that upstream and the context.
7. Answer. Upstream refusals pass with their code; internal faults become a plain `503`.

Cache: in memory, by digest of the handle and the exact question, 5 s, bounded in size, contexts for reads only. Sign-out
through this instance removes its entries at once. Refusals are not cached, except an unknown handle for 1 s.

Limits that protect one tenant from another: places and rate are also counted by tenant and by book, below the total. Limits stay
in memory for each instance; a shared limiter would need new infrastructure and is not proposed.

## Routes

Existing routes keep path and method. Their permission in the gateway changes from `gateway:staff` to the exact names:

| Route | Required | Optional | Class |
| --- | --- | --- | --- |
| Player reads of events, markets, prices, navigation | `experience:read` | | READ, may be public |
| `POST /staff/v1/trading/instructions` | `trading:instruct` | `trading:publish` | MUTATE |
| `POST /staff/v1/trading/suspensions`, `/locks`, `/follow-rules`, `/derivative-families` | `trading:protect` | `trading:instruct`, `trading:publish` | MUTATE |
| `POST /staff/v1/trading/line-profiles` | `trading:configure` | | MUTATE |
| `POST /staff/v1/trading/responsibilities` | `trading:instruct`, `trading:publish` | | MUTATE |
| Staff trading reads, `GET /staff/v1/trading/standing-work` | `trading:read` | | READ |
| `GET /staff/v1/trading/ticker`, staff realtime sessions | `trading:ticker` | | READ, MUTATE |
| `GET` board and offers | `board:read` | | READ |
| `POST` board and offers | `board:withdraw` | `board:write` | MUTATE |
| Partner odds routes | `odds:push` | | READ, MUTATE |

New groups: `/player/v1/auth/**`, `/player/v1/me/**`, `/staff/v1/auth/**`, `/staff/v1/me/**`,
`/staff/v1/organization/**`, `/staff/v1/access/**`, `/staff/v1/players/**`, `/staff/v1/integrations/**`, and under
D012-17 `/staff/v1/catalog/**`, `/events/**`, `/markets/**`, `/pricing-policies/**`, `/models/**`, `/feeds/**`. Each is a list of
exact operations. S02's `evaluations`, `standing-authority`, `session-checks`, `jwks` and recovery calls have no route.

`GET /staff/v1/me/scopes` returns the tenants and books where the person has something to do, with the permissions and
the state of each book, so that a screen can offer the right books. It is for display; each command is judged again.

**Taking off the board when identity is down.** The path above needs S02 and S01. S14 by itself needs nobody to take an event off or to suspend an offer, and that must
stay usable. Proposed (D012-22): a **takedown credential** at S14, reachable only on the internal network, with `board:withdraw` and `board:read` in explicit scopes and nothing else;
and one S14 command that takes a whole book off the board and answers with what it took down and what it could not. It cannot publish, lift, close for good or price.

- One credential for each tenant and named holder, kept sealed, with an expiry. The holder is an operator with access to the internal network, so the runbook names who that is, how a trading desk reaches them, and how fast (owner, D012-22).
- It works for the **whole incident**, and is replaced after it. Callers of S14 are read at start, so a replacement restarts S14. Therefore the next digest is staged in advance as the second digest of the entry, and the old one is removed at a quiet time. Both digests work from the start and share the one expiry of the entry, so both are kept sealed, and moving the expiry is a planned restart as well.
- Each use raises an alert, and a louder one while S02 is healthy.

It is part of the runbook "S02 unavailable" and of a drill. Without it the only protection in such an hour is that offers lapse by themselves.

**Anonymous reads.** A route marked public without a cookie asks S02 for an `ANONYMOUS` context for the book of the host.
S02 gives one only if the policy `public browsing` of the book is on. S35 answers with the same public view and nothing
else. There is no anonymous connection in realtime in this spec.

**Player account context.** On a brand host there is one book and so one account. A player with accounts in A and B who is on
A's host cannot address B. Changing the book in a portal means another `Ebenyra-Scope`; S02 and S03 decide again for each request.

## Errors

| Case | Answer |
| --- | --- |
| No, expired or revoked session | `401 UNAUTHENTICATED` |
| More assurance needed | `401 STEP_UP_REQUIRED` with the level |
| Signed in, not allowed, scope visible | `403 FORBIDDEN` |
| Scope not visible to the person | `404 NOT_FOUND` |
| Book suspended | `409 BOOK_NOT_ACTIVE` for a person who may see the book |
| S02 or S01 not available | `503 AUTHORITY_UNAVAILABLE`, retryable |
| Too many requests | `503 RATE_LIMITED`, as today |

## Realtime

S35 keeps issuing tickets and keeps `realtime_session`: it is the state of a delivery, not an identity. What ends is its
judgement by configured credentials (`ConfiguredIssuers`). Rows get the subject, the session identifier of S02, the
audience and the last positive check; the caller and the credential digest leave.

```mermaid
sequenceDiagram
  participant B as Staff browser
  participant G as API gateway
  participant E as S35
  participant W as WebSocket gateway
  participant I as S02
  B->>G: POST /staff/v1/realtime/sessions (scope: the first book)
  G->>I: evaluate trading:ticker
  G->>E: open + context
  E-->>B: ticket (30 s, once), session id
  B->>W: upgrade, Origin, ticket
  W->>E: redeem (ticket, observed Origin)
  E->>E: consume once, only if the origin equals the stored one
  E->>I: session check, now
  E-->>W: session, audience, tenant, limits
  B->>W: SUBSCRIBE book A1, cursor
  W->>E: authorize subscription (session, A1)
  E->>I: check trading:ticker in A1
  E-->>W: allowed
  loop every second
    W->>E: read for sessions and books
    Note over E,I: S35 checks sessions and books in one batch every 2 s
    E-->>W: entries, and which sessions and books are no longer allowed
  end
```

| Subject | Player | Staff |
| --- | --- | --- |
| Connection bound to | one book, one account where the channel is private | one tenant |
| Subscription | book of the session | any book of that tenant, each judged alone |
| Channels | navigation, board, markets | `trading.odds-ticker` |
| Subscriptions for one connection | 8 | 16, at most 8 books (proposed) |
| Quota of a book | counted when it connects | counted when it subscribes |

- The ticket is judged for one book, because `trading:ticker` has the scope of a book. The connection takes from it only the tenant and the person; every
  subscription is judged by itself. Losing that first book does not end the others.
- The exact origin is stored with the ticket and compared by S35. The fixed list of origins of the live gateway cannot know the domains of brands; it asks S35.
- A trader with books of two tenants uses one connection for each tenant. One browser session serves both. More than eight books need more
  connections, up to four for a session (proposed).
- Following all books of a tenant is a list of books made by the client from `me/scopes`. A new book is not added by
  itself; the notice `SCOPES_CHANGED` tells the client to read `me/scopes` again.
- An open ticker is no activity: renewing a ticket and reading do not extend idle time. Two minutes before the session ends
  the notice `SESSION_EXPIRING` is sent, and one factor renews it without losing the subscriptions ([sessions](identity.md#sessions)).
- The scope in `SUBSCRIBE` already has tenant and book in `realtime.v1.schema.json`. New are the notices above,
  `SUBSCRIPTION_REVOKED` with `subscriptionId`, and close codes 4403 (authority lost) and 4503 (authority not
  confirmed, try again). They make version 1.1; clients of 1.0 treat an unknown frame as a reason to read again, which has to be checked
  against the frontend contract.
- An entry of the staff ticker names the originator (opaque identifier) beside the workload, so that a shift lead can see who set a price. It is an optional field of S13's facts and of the feed that S35 reads; consumers accept it before S13 writes it. S35 stores it in a nullable column and not in its stored JSON, which the previous image could not read.
- Player private channels do not exist yet. When they do, the account comes from S35's session and never from the
  client.

**Limits for revocation.** Check every 2 s, read every 1 s, deadlines of 3 s. Expected: closed or silent within 5 s of the
commit at S02. Hard limit: S35 hands out no data for a session or book whose last positive check was **sent** more than 10 s ago, by its own monotonic clock. An answer already under way may still arrive, up to the read deadline of 3 s, so a client sees at most 13 s (player prices 33 s). If S02 does not
answer, staff subscriptions stop after 10 s and connections close with 4503; player price streams stop after 30 s,
because they show public prices of the book. No new ticket or subscription is given meanwhile.

**Reconnecting.** A new ticket, a new snapshot over HTTP, then `SUBSCRIBE` with its cursor. A client waits a random time up to a
growing limit, so that the return of S02 does not cause a rush. A cursor grants nothing: replay is judged like a new subscription.

**The live gateway is trusted for delivery, not for authority.** With its credential it can read what some live session may
read. S35 therefore accepts a read only for sessions that were redeemed, and names the book in each answer.
