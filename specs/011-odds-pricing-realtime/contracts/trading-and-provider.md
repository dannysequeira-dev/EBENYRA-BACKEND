# S08 / S13 — trading and partner ingress contract

Status: proposed v1. All paths are versioned; exact existing platform
authentication/error infrastructure must be reused. Never trust actor,
tenant/book entitlement or asserted service authority from an unverified body.

## Trading commands

Staff namespace routed by API gateway, service owners reauthorize.
Proposed paths (internal equivalents use /internal/v1):

| Endpoint | Responsibility |
| --- | --- |
| POST /v1/staff/trading/instructions | SET_MARKET_PRICES, ADJUST_SELECTION_ODDS, MOVE_MAIN_LINE, SET_MODEL_STRATEGY |
| GET /v1/staff/trading/instructions/{id} | Durable status and receipt, authorized scope |
| GET /v1/staff/trading/history | Query by event, market, profile, source, bounded time/after/limit |
| POST /v1/staff/trading/follow-rules | Versioned create/change, explicit source, target, allowed family, TTL |
| POST /v1/staff/trading/overrides | Manual lock/override, explicit expiry/unlock, expected version |
| POST /v1/staff/trading/line-profiles | Create/configure/retire bounded profile and scope |
| POST /v1/staff/trading/events/{id}/board | ON_BOARD or OFF_BOARD command through S14 |
| POST /v1/staff/trading/markets/{id}/availability | Suspend/resume/close request through S14 |
| GET /v1/staff/trading/events/{id} | Authoritative scoped trading detail, market/price versions and history links |

Envelope: tenantId, bookId, profileId where applicable, idempotencyKey, reason,
expectedInstructionRevision or expectedConfigRevision, expected price/board
version(s), eventId, marketId, type and type-specific bounded input. Actor and
credential identity resolve from authenticated context; reject actor spoofing.
No blind overwrite; a stale version is a conflict requiring fresh read.
A line move includes old and target market IDs, pinned market/fixture
revisions, line specifier, family ID and expected main-pointer revision.
Target must be compatible defined S10 identity; no mutation of old market
or selection. Price target before main pointer becomes effective (or refuse/
suspend); former line can remain an explicitly configured alternate.
MAIN profile is the default scoped view, not a shared implicit global
profile. Other profiles explicit bounded configuration, same constraints,
no player assignment. No recursive inheritance; versioned one-level parent
MAIN only if configured. Profile resolution pinned, no silent fallback.

FollowRule source can be a registered reference provider or authorized
same-tenant source book/profile; no cycles or follow-of-follow in this slice.
Separate provider source identity from trader identity. Use explicit per
target precedence: required hard security/availability/policy guard,
active manual lock/override, selected authorized follow source, otherwise
configured manual/model strategy. Expiration does not reopen or silently
apply an old quote: require a newer fresh compatible input and validated
publication. Record skipped/locked proposals and reasons. Scope each rule
to book/profile/event/family; no cross-tenant import or implicit source
access. Keep actual Circle Games, player limits, high-risk two-person
approval, risk overlay and assignment out of scope. No privileged bypass
even for staff.

Durable instruction lifecycle RECEIVED, VALIDATING, CALCULATED,
PUBLICATION_PENDING, APPLIED, REJECTED, FAILED/NEEDS_REVIEW (explicit
retryability; confirm terminal status rather than guess). Status may use
existing equivalent conventions. Record immutable transitions, timestamps,
actor/credential or provider identity, reason, original input hash and
normalized evidence, prior and new price/line/board versions, source,
model/evaluator/policy/ladder, mathematical explanation and derivative
generation, affected IDs, correlation/causation, failure/refusal code.
Bound data and redact credentials. An identical retry returns receipt or
current durable status, never recalculates with a changed dependency.
Audit rejected/no-op instructions without treating rejection as published.
Authorization failure logs are redacted, and may not disclose other scopes.

Orchestrate S12 and S14 over authenticated owner APIs with stable per-step
idempotency keys, explicit timeouts/status lookup and bounded retry.
Persist intent before remote calls; no remote call while a DB transaction
holds locks. Record unknown outcome, confirm by key before advancing.
A complete generation (exact affected member set) is eligible for publication
only after every included batch is present and validated. On incomplete
generation, keep a prior still-valid coherent generation or suspend all
affected markets; never mix versions. OFF_BOARD and terminal status take
precedence. Concurrent operations compare expected versions including
generation/board intent; stale completion cannot overwrite newer price or
board state. Recover with durable status, not compensation that rewrites
history.

## Third-party input contract v1

S08 provides REST push `POST /v1/partner/odds/proposals`
and authorized status lookup by proposal receipt. Version negotiated by
path/schemaVersion. Authenticate machine credential with explicit provider,
tenant/book and mapping authority, separate from staff/player. Do not accept
arbitrary providerId, external URL, dynamic script or secret. Partner-supplied
events/markets are references only: no canonical creation/lifecycle/result
commands in S08. SSE/WS adapters pull from configured trusted sandbox endpoint
using bounded connection/request and message sizes, credential reference and
exact same schema/normalization. Real network I/O to local synthetic provider
only. SSE client sends Last-Event-ID on reconnect; external WebSocket client
authenticates, subscribes and resumes by provider cursor. Adapter SPI
implements connect/read/resume/health and maps source DTO -> normalized
proposal; a second source can use another adapter without changing S11/S12
or S13 domain. No outbound arbitrary URLs, disable redirect or validate
every hop, allowlisted host/endpoint, no secret logging.

Example synthetic proposal (complete two-way defined market; IDs are
illustrative external strings, not EBENYRA UUIDs):

```json
{
  "schemaVersion": 1,
  "providerId": "synthetic-reference-a",
  "tenantId": "authorized-tenant-uuid",
  "bookId": "authorized-book-uuid",
  "streamId": "football-prices",
  "messageId": "quote-0104",
  "sequence": 104,
  "cursor": "104",
  "observedAt": "2026-12-24T18:00:00Z",
  "expiresAt": "2026-12-24T18:00:15Z",
  "externalEventId": "fixture-001",
  "externalMarketId": "total-25",
  "oddsFormat": "AMERICAN",
  "selections": [
    {"externalSelectionId": "over", "odds": "-115"},
    {"externalSelectionId": "under", "odds": "-105"}
  ],
  "reason": "Synthetic provider quote update"
}
```

The example TTL is illustrative only; actual maximum age/clock skew are
versioned sandbox configuration with tested bounds. Fields use closed enums,
canonical exact strings and validated timestamps, positive bounded sequence,
nonempty bounded IDs. Resolve mapping with authenticated provider and exact
tenant/book/stream; verify pinned event/market/selection revisions match a
complete defined market. No free-form matching by name, guessed line or
partial selection patch. Mapping changes versioned and audited, never
reinterpret old receipts; source quote mapped into S13 proposal with exact
hash and original source evidence. Receipt kinds ACCEPTED_FOR_PROCESSING,
DUPLICATE, REJECTED plus reason; HTTP accepted does not mean price published.
Persist source sequence/receipt before acknowledging.

Durable cursor per provider/tenant/book/stream. Duplicate same source
identity+payload returns prior receipt; same identity different payload is
a conflict; older sequence is ignored/rejected and cannot advance. Unexpected
gap marks source unhealthy, blocks dependent publication, asks resume/full
snapshot with validated watermark (never skip silently); bounded quarantine.
A fresh full snapshot with explicit sequence/watermark and mapped complete
markets can recover under protocol; no automatic replay of stale prices.
Future skew, expiry, missing selections, bad format, scope mismatch, malformed
mapping or quota excess refused and observable. Validate freshness at S08,
S13/S12 and S14, including expiry on idle feed; only affected market scopes
whose policy depends on source suspended, independent explicit manual/model
operation allowed. On recovery require fresh source and validated explicit
resume policy; a feed message cannot re-onboard an event.

Propose concrete OpenAPI/JSON Schema and versioned sample files during
implementation. Schema tests (including rejected payloads) must run against
actual endpoints and local provider adapters. No external vendor chosen,
no vendor field assumptions, no production connectivity.

Schema version 2 is version 1 with `mainLine`, the line that the provider has its main market at now, for a mapping
that sets `followsLine`. Its mapped market is an anchor that supplies everything but the line. These receipts are read
only through `GET /internal/v1/feed/markets/{marketId}/line-proposals`; see `derivative-families.md` (DF-09).
