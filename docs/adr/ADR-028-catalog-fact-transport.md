# ADR-028 — Kafka transport for catalog facts

- Status: accepted by the owner on 2026-12-26, under D011-4, for the isolated development sandbox and the local
  quality gates only. The broker stays disabled in the sandbox until every enabling condition below is met and shown.
- Date: 2026-12-25
- Owner: Danny Sequeira
- Affects: S07, S10, S12 and S14 as producers, S14 and S35 as consumers; `infrastructure/outbox`, a new
  `infrastructure/messaging`
- Related: ADR-015, ADR-018, ADR-024 D3, ADR-026

## Context

ADR-015 names a Kafka-compatible log as the broker target and introduces it only with the first real consumer. S14
is that consumer: today it learns of a sporting change only at the next board command, so a cancelled event can stay
visible for up to the authority age. The producers already write facts to their outboxes with a derived identity and
a natural key.

## Options

- Keep bounded synchronous reads only. No new component, and the visibility gap stays.
- Kafka in KRaft mode, one node in the sandbox (chosen; the product ADR-015 already accepts).
- Another broker. No comparison was run and nothing calls for reopening ADR-015.

## Evidence

Image scan on 2026-12-25 with the scanner of the image gate, fixable HIGH and CRITICAL findings only:

- `apache/kafka` 4.2.2, 4.3.0, 4.3.1, 4.3.2 and 4.4.0 as published all have such findings.
- 4.3.2 (`sha256:852a0d49fc4e656b022e7f23785411802c9a088c78a7c5e39f33969de9c227a7`) has them only in Alpine
  packages. After `apk upgrade` on top of that digest the scan reports none. No jar of the distribution is changed.

No load, ordering or recovery measurement exists yet.

## Decision

This is the accepted **target**. What of it is built is listed under "Enabling conditions"; do not read a sentence
here as evidence that the code does it.

- **Scope.** A single-node KRaft broker in the development sandbox and the local gate. It is not a production or
  high-availability topology.
- **Producers.** Only S07, S10, S12 and S14 may be relayed; S07, S10 and S12 (to S14) and S14
  (to S35) are. S14 facts
of offers stored before they stated selections are recorded as excluded, apart from delivered ones, and never sent.
No financial outbox is enrolled. The legacy `SelectionDefined`
  rows that name a market as their aggregate are never relayed.
- **Topics and order.** One topic per producer, `ebenyra.facts.<producer>.v1`, keyed by tenant and aggregate id, so
  the facts of one aggregate keep their order.
- **Delivery and durability.** At least once **while the acknowledged log survives**, `acks=all`. With one replica
  an acknowledged fact lives on one node only, so delivery is not lossless: loss of the log is repaired from owner
  state, not from the broker. A relay publishes a committed outbox row and then records it in its own
  `outbox_delivery` table; a crash between the two sends the row again. Rows are chosen by a pending marker that the
  database writes with the fact and removes with its delivery or exclusion record, not by a sequence cursor, because a
  lower sequence can commit after a higher one (amended on 2026-12-28 with the owner's approval, for the four
  publishers above).
- **Order.** The facts of one aggregate are expected in version order only while its writer serialises them and the
  topic and its partition count do not change. Consumers do not rely on it: every projection guards by revision.
  There is no order across aggregates.
- **Envelope.** The stored fact: identity, producer, type, schema version, aggregate type, id and version, tenant,
  book when the producer has one, payload, and as `record` everything else the producer stored with it, such as
  times, causation, actor and payload hash. Nothing is invented at publication.
- **Consumer.** One record at a time goes through the transactional inbox in the transaction of its effect. A fact
  older than what was applied changes nothing. For an owner's fact about another's state, such as S07 at S14, it only
  lowers availability; raising it needs a fresh authoritative read. A projection such as S35 shows what S14 states. One relay instance per producer is assumed.
- **Positions and gaps.** The position is the consumer's own, kept in its database and written after the effect, so
  it may lag and never leads; a restored database rewinds with it. The broker's offset is not authority. A missing
  position, an offset no longer retained, truncation, a position beyond the end or a changed topic or partition
  count stops consumption as current: the consumer records the end of the log, rebuilds or reconciles from
  authenticated owner reads, consumes up to the end recorded afterwards and only then serves. It never continues
  from the earliest retained record in silence.
- **Conflict and poison.** A fact that contradicts an accepted one, or cannot be read, is stored as evidence and
  blocks the narrowest scope that can be proven: the event, else the tenant, else the consumer. A handler failure is
  retried a bounded number of times with growing delays and then treated the same way. Failure of the consumer's own
  database or of the broker moves nothing and is shown as stalled. Quarantine is observable and is released only by
  an operator rebuild or reconciliation. A relay never skips a fact.
- **Withdrawal races.** A consumer keeps the latest statement of each owner aggregate even when nothing depends on it
  yet, and a command compares its owner read with that statement under the same lock, so that a withdrawal
  arriving during a command is not overwritten by the older read.
- **Access.** An internal listener only, one principal per service and access control lists that let a producer
  write only its topic and a consumer read only what it consumes. Credentials of the sandbox are synthetic.
- **Code boundary.** Broker client classes live in `infrastructure/messaging` only, which the architecture gate
  enforces. Services see neutral records and ports.

## Consequences, risks and rollback

- One more container in the sandbox and the gate. The memory floor of the local gate has to be measured again.
- The client library must not add compression codecs that the executables do not use; facts are sent uncompressed.
- A broker outage delays facts and loses none: the outbox keeps them. Availability never rises because a fact is
  missing, since authority ages out.
- Rollback: stop relays and consumers and remove the broker. A relay built before the exclusion record would send
  excluded rows, so the relay stays off when rolling back below it. Outbox rows and every synchronous read stay. A relay
  built before the pending marker still works: the record of a delivery clears the marker.

## Invalidation

Expiry of prices and authority is the fail-closed fallback, never the only way a dependency takes an offer down.

- **Through the broker:** S07 status, S10 archive or new market revision, S12 newer price. A newer applicable and
  accepted price locks **only the offer it supersedes**; unrelated, rejected, duplicate or stale calculations lock
  nothing. Reopening needs an authoritative revalidation.
- **Without the broker** (the publishers stay those four): provider degradation (S08), model retirement (S11),
  trading suspension (S13) and relevant policy changes reach S14 as authenticated owner commands that the owner
  records with its own state and repeats until S14 has acknowledged them.

## Enabling conditions

Set by the owner on 2026-12-26. None is met until shown by evidence.

1. Bounded retries with backoff, observable quarantine, fail-closed handling of poison and conflicting facts.
2. Explicit sandbox retention and resource bounds.
3. Authoritative snapshot bootstrap and watermark-based recovery when retained history is not enough.
4. Historical facts kept; a proven legacy cutover in which excluded rows are recorded apart from delivered ones.
5. Ordering and durability stated only as far as evidence shows.
6. Authentication per service, least-privilege access lists, private listeners and network isolation.
7. A Kafka image from a pinned base digest with locked package and library versions that fails on drift, with
   vulnerability scan and SBOM. Bit-identical reproducibility is not claimed.
8. Tests for broker restart, consumer restart, duplicates, retention gap, restore and offset recovery.
9. The required dependency invalidation paths, without enrolling a financial outbox.

**Commands without the broker, as built:** S11 (a retired model version), S08 (a degraded stream), S12 (a later
pricing policy) and S13 (a trading suspension or its lifting, by version) record the fact in their outbox and send it to S14 until it is acknowledged, each with its own
credential. S14 keeps it and refuses to publish or resume a price that depends on it. A reference price names its source
as free text, so a degradation takes down every price of the tenant and book that rests on a reference quoted before it,
including one adjusted by hand on one side. Times are
the owner database's clock and, for a reference, the quote time that the caller states to S12, which only
refuses one in the future. A one-side price stored before its origin was kept cannot be told from a typed one and stays
until it expires.

**Broker access, as built:** `deploy/compose.facts.yaml` adds the broker to the sandbox only when named. SASL PLAIN
with one synthetic login per service, deny by default, grants per topic, no published port and an internal network of
the broker and its clients. There is no TLS. `scripts/check-facts-access.sh`, run by the image gate, compares the grants with the exact set and shows that a
granted write and read work and that others and a wrong secret are refused. `scripts/check-facts-drill.sh`, also in the image gate, runs the five services
against it and shows the player view following the board through a broker restart, a consumer restart and a lost log,
facts delivered again changing nothing, the view catching up after a restore of its database,
and a fixture status passing through both consumers. Alerts for stalled, blocked and quarantining consumers, unsent facts and unacknowledged
invalidations are loaded in the sandbox; none has been seen to fire. The runbook is
`docs/operations/facts-transport.md`. The override stays opt-in.

**Built today:** the S07, S10 and S14 relays with delivery and exclusion records, the S12 relay, S14's market and price consumers with their statements of each market and price, the S14 and S35 consumers with their
inboxes and revision guards, S14's owner statement for S07 events against the withdrawal race, event-level distrust on
a conflicting fact, consumer-held positions with their leader epoch, recovery from the owner when the log cannot
continue a position (lost retention, another topic identity or partition count), the S35 rebuild from the S14
snapshot, eight attempts with doubling delays, quarantine records that block the event or the whole consumer, operator
release (S35 rebuild, S14 `POST /internal/v1/board/reconcile`) and the `ebenyra.facts.stalled` and
`ebenyra.facts.quarantined` meters. One listener instance per consumer is assumed; two would supersede each other's recovery.

**Not built or not shown:**

- A log that was cut and grew again is detected by the client's leader-epoch check, which no test here exercises.
- In normal reading S35 can lag the log end. After a recovery it stays closed until it has read to the end recorded
  after it; S14 does not wait and serves while it recovers.
- S14's recovery can miss a board put on by a command in flight, until its next renewal.
- A market or price recovery, or a blocked market or price consumer, can miss a command in flight or let a fresh
  publication open. Markets have no renewal; such an offer ends with its `validUntil` or with the board's authority,
  whichever is first, five minutes at most.
- A lowered or reused market revision after an S10 restore is not reconciled. No owner restore is reconciled by
  itself; the runbook states the operator steps. After an S13 restore, a suspension with a version S14 has already
  passed takes the offer down but is not kept as a hold.
- While its consumer is blocked, S14 can still put an event on from a fresh S07 read and sees a later withdrawal only
  at renewal.
- A restored S14 has lost acknowledged invalidations until an operator makes the owners state them again (runbook);
  nothing detects the restore, and a publication made before that is done is not refused.
- An event that stays blocked by a quarantined fact has no lasting alert.
- Truncation detected by leader epoch is not proven.
- There is no tenant-wide block: a record that names no usable event blocks the whole consumer.
- The broker image locks its Alpine packages and jars and is scanned by the image gate. No test shows what happens
  when retention or memory is reached under load. No load measurement exists.
- The invalidation relay of S08, S11, S12 and S13 is bounded by a partial index, not by markers.

## Not decided here

Production topology, hosting, encryption in transit between hosts, retention, partition counts, financial outboxes
and any other broker need their own decision.
