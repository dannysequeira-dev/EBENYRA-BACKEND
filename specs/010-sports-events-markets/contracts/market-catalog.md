# S10 market-catalog: internal API and facts

Permissions `markets:read` and `markets:write`, explicit scopes only. Every request names `tenantId` and `bookId`,
which the credential must cover; data is keyed by tenant. Errors are `{"code", ...}` with the platform's HTTP mapping.
A market here is a definition of what could be decided: it has no price, offer, stake or result.

## API

| Call | Body or parameters |
| --- | --- |
| `POST /internal/v1/market-types`, `POST /internal/v1/market-templates` | `code`, `name`, `content` |
| `POST /internal/v1/{market-types\|market-templates}/{id}/revisions` | `expectedRevision`, `name`, `content` |
| `POST .../{id}/revisions/{revision}/activation` | scope, key, reason |
| `POST .../{id}/archive` | `expectedRevision` |
| `GET .../{id}` | optional `revision` |
| `GET /internal/v1/market-templates` | `sportId`, optional `periodCode`, `after`, `limit` 1..100 |
| `POST /internal/v1/markets` | `eventId`, `templateId`, `periodCode`, `specifiers`, `selections`, `define` |
| `POST /internal/v1/markets/{id}/selections` | `expectedRevision`, `selections`; DRAFT only |
| `POST /internal/v1/markets/{id}/definition` | `expectedRevision` |
| `POST /internal/v1/markets/{id}/archive` | `expectedRevision` |
| `GET /internal/v1/markets/{id}`, `GET /internal/v1/markets?eventId=` | list: `after`, `limit` 1..100 |
| `GET /internal/v1/markets/{id}/history` | revision, state, actor, reason, time, selection count; `after` revision, `limit` |
| `GET /internal/v1/market-types` | every type, drafts and archived ones included; `after`, `limit` |
| `GET /internal/v1/market-templates` without `sportId` | every template, drafts and archived ones included |

Every command also takes `idempotencyKey` and `reason`. A repeated key with the same command answers as the first one
did; with another command it is `IDEMPOTENCY_CONFLICT`.

## Definitions

`content.type`: `specifiers[{name, kind, required, scale?, unit?, options?}]`, `participants` `NONE|SIDES|PLAYERS`,
`outcomes[]`. `kind` is the closed set `DECIMAL, BOOLEAN, OPTION, SIDE, PLAYER, EVENT_TYPE, STATISTIC,
ELAPSED_INTERVAL`. There is no expression or rule language.

`content.template`: `typeId`, `typeRevision`, `sportId`, `sportRevision`, `periods[]`, `eventTypes[]`, `statistics[]`,
`ruleContractId`, `ruleContractVersion`. The settlement rule is a symbolic reference that nothing resolves; a market
reads `ruleResolvable: false`.

Drafts are revised; an active revision never changes. Activating a template requires its type revision to be the active
one and its sport revision to be the current active one.

A template lists several event types or statistics only when the type has a **required** specifier that says which
one; otherwise it lists at most one. A line with a unit needs a listed statistic of that unit. An event type or statistic without listed periods is allowed only in the sport's whole contest,
the single period without a parent; with several such periods it is allowed in none. Player conditions need a
statistic measured on an individual, and no participant condition takes a measure of the whole event.

## Markets

`specifiers` is `[{name, value}]` and every value is a JSON string. `selections` is `[{outcome}]` or
`[{participantId}]`.

Identity is tenant, event, market type, period and the canonical specifiers: fields sorted by name, numbers as exact
decimals without trailing zeros (`2.50` is `2.5`, `-0` is `0`). The same identity under the same template revision,
type revision, rule and sport revision is `MARKET_ALREADY_EXISTS`; under another it is `MARKET_KEY_CONFLICT`. An
archived market keeps its identity.

Creating, adding selections and defining read the current fixture from S07 and the pinned sport from S06, outside any
transaction. The fixture must be `SCHEDULED`, `IN_PROGRESS` or `SUSPENDED` (`FIXTURE_NOT_DEFINABLE`), of the template's
sport revision (`INCOMPATIBLE_REFERENCE`). An owner that gives no answer is `503` (`CATALOG_UNAVAILABLE`,
`EVENTS_UNAVAILABLE`). The owner's answer may change before the commit; the market keeps the pinned revisions.

A defined market needs every declared outcome, both sides when sides are selections, a player when players are
(`INCOMPLETE_MARKET`). Its meaning and selections never change.

## Facts

Written to the service's `outbox_event` in the transaction of the change; no relay or consumer exists.

| Type | Aggregate | When |
| --- | --- | --- |
| `MarketTemplateChanged` | `MarketTemplate` | activation or archive of a template |
| `MarketDefined` | `Market` | a market becomes `DEFINED` |
| `SelectionDefined` (schema 2) | `MarketSelection`, `subject` = selection key | once per selection, with `MarketDefined` |
| `MarketArchived` | `Market` | a market is archived, also a draft with no earlier `MarketDefined` |

Changed by Spec 011 (T101). A selection is its own aggregate, derived from tenant, market and selection key; its payload
names `marketId` and `marketRevision`. New facts are unique on `(aggregate_id, event_type, aggregate_version)`
(migration `V2`). Earlier `SelectionDefined` rows (aggregate `Market`, schema 1) are kept unchanged and are never to be
relayed: a consumer starts from a snapshot of this service. Markets archived before this change have no fact. The
previous binary cannot define a market once `V2` is applied, so roll forward. This does not close RB-7.

The identity of a fact derives from tenant, aggregate, type, aggregate version and subject. The envelope is the one of
S07 (`contracts/event-lifecycle.md`).

## Example: which side scores first in the first 15 minutes, or neither

```json
{"eventId": "…", "templateId": "…", "periodCode": "REGULATION",
 "specifiers": [{"name": "event", "value": "GOAL"}, {"name": "window", "value": "0,900"}],
 "selections": [{"participantId": "…home"}, {"participantId": "…away"}, {"outcome": "NONE"}],
 "define": true}
```

The window is elapsed seconds with the start in and the end out. No clock, goal or result is observed by this service.

## Accepted limits

- No read of a market by its identity fields, no list across events, and no read of the facts besides the outbox
  table. The definition lists read each revision separately; definitions have no history read.
- Refusals do not name the conflicting market or reference.
- Idempotency keys are shared by every caller and book of a tenant.
- Selections are never removed and an archived market keeps its identity: a draft with a wrong selection, or one whose
  template was revised, can only be archived, and that identity cannot be defined again for the event.
- A fixture keeps the immutable sport revision it was created with. After a newer one is activated, a template
  already active on the fixture's pinned revision can still create or complete its markets. New fixtures and template
  activations require the current revision. An archived sport, inactive revision or mismatched reference is refused.
  Keep distinct template identities active for different sport revisions while their fixtures coexist; superseding
  or archiving the template itself still prevents new market work on its old template revision.
- A decimal line is signed. Whose line it is is stated only when the type has a `SIDE` or `PLAYER` specifier; nothing
  makes a type that means a handicap have one.
- The command hash covers the values as stated (`2.5` and `2.50` under one key conflict).
