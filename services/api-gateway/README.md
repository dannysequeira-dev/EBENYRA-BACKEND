# API gateway

Profile: Infrastructure-oriented (ADR-018); no database. Sandbox only.

The one way in from outside for three audiences: `/player/**`, `/staff/**` and `/partner/**`. It forwards only the
operations listed in `domain/Routes.java`; everything else does not exist from outside.

Authorization. It authenticates the bearer token against its own list of callers, requires the permission of the
audience, refuses a scope named in the query that the caller does not hold, and passes the same token on. The service
behind authenticates that token itself and judges permission and scope again. The gateway has no credential of its own,
adds no identity header, passes no header of the caller other than the token and a well-formed correlation identifier, and writes no token to logs.

Bounds: 256 KiB request bodies, JSON only, received within 10 s; 2 MiB answers; one deadline for the whole exchange
with a service; 512 connections; requests per caller per second, and requests in flight altogether, per caller and per
service, held in memory per instance. A place is taken before the body is read and held until the answer is written.
Nothing is retried: after no answer to a write, repeat it with the same key. A limit is answered 503 with its code.

Sandbox limit: each audience has one workload token, so all its clients share one rate and one set of places.

Not for production: static workload tokens instead of an identity provider, no TLS in the sandbox, no shared rate
limit across instances, no web application firewall.

## Routes of people (Spec 012, C5-1)

`domain/EdgeOperations.java` lists the other half: sign-in and own account (`/player/v1/auth|me`, `/staff/v1/auth|me`),
`/staff/v1/organization/**` (S01), `/staff/v1/access/**` (S02) and `/staff/v1/players/**` (S03). There the gateway reads
a `__Host-` session cookie, checks origin and `Ebenyra-Request` on a change, takes `Ebenyra-Scope` for staff and the
host for players, asks S02 for a context bound to the request, and calls the owner with its own credential. It passes no
header of the browser on. Reads reuse a context for at most 5 s. Bodies are at most 64 KiB.

The paragraphs above describe the legacy routes, which keep their workload tokens and exist in sandboxes only. The
sandbox serves the gateway with TLS and a synthetic certificate made at start. S02 has no signing key there, so no
command of a person reaches an owner in the sandbox; `tests/identity-e2e` covers that path.

| Variable | Meaning |
|---|---|
| `EBENYRA_STAFF_HOST`, `EBENYRA_PARTNER_HOST` | Fixed hosts; blank closes the staff routes of people |
| `EBENYRA_IDENTITY_URL`, `_TOKEN`; `EBENYRA_TENANCY_URL`, `_TOKEN`; `EBENYRA_PLAYERS_URL`, `_TOKEN` | Owners and the credential of the gateway at each; without them the route is unavailable |
| `EBENYRA_IDENTITY_DEADLINE`, `EBENYRA_OWNER_DEADLINE` | 5 s and 10 s |
| `EBENYRA_GATEWAY_PER_TENANT`, `_PER_BOOK`, `_TENANT_PER_SECOND`, `_BOOK_PER_SECOND` | Limits below the total |
