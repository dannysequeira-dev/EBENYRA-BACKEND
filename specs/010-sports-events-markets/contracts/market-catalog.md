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
| `SelectionDefined` | `Market`, `subject` = selection key | once per selection, with `MarketDefined` |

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

No read of a market by its identity fields, no list across events, and no read of the facts besides the outbox table.
