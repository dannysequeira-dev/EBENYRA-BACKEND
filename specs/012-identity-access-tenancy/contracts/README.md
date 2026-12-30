# Spec 012 — proposed contracts

All paths, fields, codes and names here are proposals. No endpoint of S01, S02 or S03 exists. OpenAPI documents and
JSON Schemas for each service are written in the checkpoint that builds it and are tested against the running service.

| Document | Holds |
| --- | --- |
| [tenancy-policy](tenancy-policy.md) | S01: model, states, policy resolution, directory, API |
| [identity](identity.md) | S02: model, authentication flows, sessions, evaluation, API |
| [player-account](player-account.md) | S03: model, states, eligibility, API |
| [permissions](permissions.md) | Catalog, role templates, two-person actions |
| [delegated-context](delegated-context.md) and its [schema](delegated-context.v1.schema.json) | The signed context between S02, gateway and owners |
| [gateway-realtime](gateway-realtime.md) | Edge rules, routes, tickets, subscriptions, revocation |
| [integration-workload](integration-workload.md) | Machine principals and compatibility |
| [events](events.md) | Durable facts and synchronous guards |

## Context map

```mermaid
flowchart LR
  Player((Player)) --> GW[API gateway]
  Staff((Staff)) --> GW
  Partner((Integration)) --> GW
  Player --> WS[WebSocket gateway]
  Staff --> WS
  Google[Google OIDC] -. sign-in .- S02
  GW -->|handle, route| S02[S02 identity]
  GW -->|workload token + context| Owners[S13 S14 S35 S08]
  GW -->|workload token + context| S01[S01 tenancy-policy]
  GW -->|workload token + context| S03[S03 player-account]
  S02 -->|directory| S01
  S02 -->|account of a subject| S03
  S03 -->|policy| S01
  S01 -->|requester's authority| S02
  S03 -->|requester's authority| S02
  S35[S35 sessions] -->|session check| S02
  S13 -->|standing authority| S02
  WS -->|ticket, stream| S35
  S03 -. future .-> S04[S04 S05 S18 S20]
```

S35 and S13 appear once inside "Owners" and once alone, because they also call S02. No arrow goes to a financial
service. Not drawn: every owner that verifies contexts reads the key set of S02.

**There is a circle between S01, S02 and S03. It is proposed, not accepted: the owner decides on it with D012-4.** S02 asks S01 for the directory and S03 for an account. S01 and S03 ask S02 for keys and for
the authority of a requester. It is a circle of services, never of one request: no question makes the other side ask back.

| Missing | Start | Running |
| --- | --- | --- |
| S02, seen from S01 or S03 | starts; refuses contexts until it has keys | commands of people are refused; reads for workloads (directory, account) still answer |
| S01, seen from S02 | starts; platform permissions without a tenant work | 5 s of directory, then everything with a tenant is denied |
| S03, seen from S02 | starts | account permissions are denied |

One case differs on purpose: if S01 finds that S02 [lost or replaced history](../adr-proposals/ADR-032-identity-recovery.md), it stops answering S02's directory questions. Then S02 can decide nothing with a tenant within 5 s, also at S13 and S14.

## Rules shared by the three services

- Internal paths are `/internal/v1/...`; what the gateway exposes is listed in [gateway-realtime](gateway-realtime.md).
- Commands carry `idempotencyKey`, `reason` and, for a change, `expectedVersion`. The same key with other content is
  `IDEMPOTENCY_CONFLICT`. Keys are unique by principal and scope.
- The actor is never a field of a request.
- Errors keep the platform form `{"code","message","correlationId","retryable"}`. `404` is the answer both for what
  does not exist and for what lies in another tenant. Authentication failures use one code, `UNAUTHENTICATED`.
- Bodies are limited to 64 KiB, unauthenticated ones to 8 KiB, lists to 100 entries with a cursor.
- No remote call is made inside a database transaction.
