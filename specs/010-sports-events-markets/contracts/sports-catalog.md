# S06 sports-catalog: internal API and facts

Permissions `catalog:read` and `catalog:write`, explicit scopes only. Every request names `tenantId` and `bookId`,
which the credential must cover; data is keyed by tenant. Errors are `{"code", ...}` with the platform's HTTP mapping.

## API

`{collection}` is `sports`, `competitions`, `seasons` or `participants`, under `/internal/v1/catalog/`.

| Call | Body or parameters |
| --- | --- |
| `POST {collection}` | `code`, `name`, `definition`, `parentId` (not for a sport) |
| `POST {collection}/{id}/revisions` | `expectedRevision`, `name`, `definition` |
| `POST {collection}/{id}/revisions/{revision}/activation` | scope, key, reason |
| `POST {collection}/{id}/archive` | `expectedRevision` |
| `GET {collection}/{id}` | optional `revision` |
| `GET {collection}` | `parentId`, `after`, `limit` 1..100 (default 50) |

Every command also takes `idempotencyKey` (`[A-Za-z0-9._:-]{1,160}`) and `reason` (at most 500 characters). A code is
`[A-Z0-9][A-Z0-9_-]{0,63}`, unique among the entries of one kind under one parent, and never changes.

A reply is `{"entry": {id, tenantId, kind, parentId, code, latestRevision, activeRevision, version, archived},
"revision": {revision, state, name, definition}}`. A read without `revision` returns the **active** revision when
there is one, also while a newer draft exists. `expectedRevision` is compared with `entry.latestRevision`: send that,
not `revision.revision`. Lists return entries without names; read an entry for its name and state.

## Definitions

| Kind | Parent | `definition` |
| --- | --- | --- |
| sport | none | `scoring{unit, value}`, `periods[{code, parent?, ordinal?, clock: ELAPSED\|SEGMENT\|NONE}]`, `eventTypes[{code, subject, value, unit?, periods}]`, `statistics[...]` |
| competition | sport | `{}` |
| season | competition | `participantIds[]` |
| participant | sport | `type: TEAM\|INDIVIDUAL`, `rosterIds[]` (a team only) |

`subject` is `EVENT`, `SIDE` or `INDIVIDUAL`; `value` is `OCCURRENCE`, `COUNT` or `DECIMAL` (a decimal states a
`unit`). An event type or statistic with no periods is measured over the whole contest only. A consumer may use a
revision only when the entry is not archived, the revision is the active one, and its ancestors are usable.

Drafts may be incomplete and are replaced by new revisions; activation checks completeness and that the parent, the
sport and every listed participant are active. An active revision never changes. Archive is permanent: it stops new
use, keeps history readable and keeps the code taken. An active participant keeps its type.

## Refusals

| Code | Meaning |
| --- | --- |
| `INVALID_COMMAND_KEY`, `REASON_REQUIRED`, `INVALID_REQUEST`, `INVALID_CODE`, `INVALID_NAME`, `INVALID_DEFINITION`, `INVALID_PARENT` | the request is malformed or incomplete (400) |
| `NOT_FOUND` | no such entry of that kind in the tenant |
| `CODE_ALREADY_EXISTS` | the code is taken |
| `STALE_REVISION` | the entry has another newest revision |
| `ALREADY_ACTIVE`, `ARCHIVED`, `PARENT_ARCHIVED` | the state does not allow the command |
| `UNUSABLE_REFERENCE` | a parent, sport or listed participant is not active, or a roster lists a non-individual |
| `PARTICIPANT_TYPE_FIXED` | an active participant keeps its type |
| `IDEMPOTENCY_CONFLICT` | the key was used for another command |

`UNUSABLE_REFERENCE` does not say which listed participant was refused.

## Accepted limits

- A definition holds at most 500 entries per list and about 200,000 characters in all. The request body itself has no
  size limit (RB-15).
- Actor, reason and time of each change are stored but no API returns them; lists carry no name or state.
- Idempotency keys are shared by every caller and book of a tenant.
- A writer scoped to one book changes data that every book of the tenant uses, with no second approver.

## Facts

Written to `outbox_event` with the change; no relay or consumer exists. `SportRegistered` (sport created),
`CatalogSchemaUpdated` (sport), `CompetitionPublished` (competition) and `ParticipantChanged` (participant) on
activation and archive. Seasons record none.

## Example

```json
{"tenantId": "…", "bookId": "…", "idempotencyKey": "create-arg", "reason": "new team",
 "parentId": "…sport", "code": "ARG", "name": "Argentina",
 "definition": {"type": "TEAM", "rosterIds": []}}
```
