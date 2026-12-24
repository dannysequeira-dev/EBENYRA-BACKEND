# S07 event lifecycle: internal API and facts

Permissions `events:read` and `events:write`, explicit scopes only. Every request names `tenantId` and `bookId`, which
the credential must cover; data is keyed by tenant. Errors are `{"code", ...}` with the platform's HTTP mapping.

## API

| Call | Body or parameters |
| --- | --- |
| `POST /internal/v1/events` | `idempotencyKey`, `reason`, `fixtureKey`, `sport`, `competition`, `season` as `{id, revision}`, `participants[] {id, revision, role, roster[] {id, revision}}`, `scheduledStart` |
| `POST /internal/v1/events/{id}/status` | `expectedRevision`, `status`, and `scheduledStart` only from `POSTPONED` to `SCHEDULED` |
| `POST /internal/v1/events/{id}/schedule` | `expectedRevision`, `scheduledStart` |
| `POST /internal/v1/event-relationships` | `type` (`PARENT_CHILD`, `RELATED`, `FAMILY_MEMBER`), `sourceId`, `expectedSourceRevision`, `targetId`, `expectedTargetRevision` |
| `GET /internal/v1/events/{id}` | `revision` optional |
| `GET /internal/v1/events/{id}/history` | revisions above `after`, oldest first, `limit` 1..100; `next` is the revision to continue after |
| `GET /internal/v1/events` | `view` (`ALL`, `LIVE`, `UPCOMING`) or `status`, `sportId`, `competitionId`, `seasonId`, `startFrom` (inclusive), `startTo` (exclusive), `limit` 1..100, `cursor` |

`LIVE` is status `IN_PROGRESS`; `UPCOMING` is `SCHEDULED`; neither compares the schedule with the clock. Order is
`(scheduledStart, id)`. `next` is opaque and null on the last page; pages are separate reads, not one snapshot.

Main refusals: `INVALID_TRANSITION`, `STALE_REVISION`, `NOT_RESCHEDULABLE`, `INVALID_SCHEDULE`, `INVALID_FIXTURE`,
`UNUSABLE_REFERENCE`, `FIXTURE_KEY_EXISTS`, `IDEMPOTENCY_CONFLICT`, `RELATIONSHIP_CYCLE`, `DUPLICATE_RELATIONSHIP`,
`INVALID_RELATIONSHIP`, `CATALOG_UNAVAILABLE` (503, nothing written).

A link changes both fixtures: each gets the next revision and one `EventFamilyChanged`, whose payload states
`relationshipId`, `relationshipType`, `sourceEventId` and `targetEventId`. Links cannot be removed in this slice, and
there is no read of stored links besides the facts and the reply of the command. `RELATED` has one stored direction.
A parameter that is present but blank or malformed is refused. `payload` is stored as the exact text that
`payload_hash` covers: the length-prefixed SHA-256 of `RequestHash.of(payload)`.

## Catalog references

Read with `GET /internal/v1/catalog/{kind}/{id}?revision=` before the local transaction, within 15 seconds overall
(1 s connect, 2 s read per call). Bounds: 32 participants, 200 participants and roster members. A repeat of an
accepted command is answered from its receipt without asking the catalog. A reference can be archived between the
read and the commit; the accepted fixture keeps its pinned revisions, and a consumer that offers or accepts wagers
must revalidate before doing so.

## Facts (`outbox_event`, nothing relays it)

Envelope: `event_id` = UUID derived from `("event-fact", tenant, fixture, type, revision)`, `event_type`,
`schema_version` 1, `aggregate_type` `Event`, `aggregate_id` (fixture), `aggregate_version` (revision), `tenant_id`,
`occurred_at`, `recorded_at`, `correlation_id`, `causation_id` and `idempotency_key` (command key), `trace_id`,
`actor`, `producer` `event-lifecycle`, `payload`, `payload_hash`. No book and no jurisdiction: the fact is tenant
scoped. Unique on `event_id` and on `(aggregate_id, event_type, aggregate_version)`. The per-fixture version is not a
stream cursor.

| Change | Facts |
| --- | --- |
| Creation (status `DRAFT`) | `EventCreated` |
| To `SCHEDULED` / `IN_PROGRESS` (start or resume) / `SUSPENDED` / `ENDED` | `EventScheduled` / `EventInProgress` / `EventSuspended` / `EventEnded` |
| To `POSTPONED` / `CANCELLED` / `ABANDONED` | `EventPostponed` / `EventCancelled` / `EventAbandoned` |
| New start time | `EventRescheduled` (with `EventScheduled` when a postponement is scheduled again with another time) |
| New link | `EventFamilyChanged` on both fixtures |

Start, suspend and resume (ids shortened; absent values are omitted):

```json
{"eventId": "f1…", "revision": 3, "sportId": "s…", "competitionId": "c…", "seasonId": "n…",
 "previousStatus": "SCHEDULED", "status": "IN_PROGRESS", "scheduledStart": "2026-09-01T18:00:00Z",
 "statusChangedAt": "2026-09-01T18:00:04.120Z"}
```

`EventSuspended` states `previousStatus` `IN_PROGRESS`, `status` `SUSPENDED`; the resume is `EventInProgress` with
`previousStatus` `SUSPENDED`; the end is `EventEnded` with `status` `ENDED`, which is not a result.

## Further limits

- Idempotency keys are shared by every caller and book of a tenant.
- A writer scoped to one book changes fixtures that every book of the tenant uses, with no second approver.
