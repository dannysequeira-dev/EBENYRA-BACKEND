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
