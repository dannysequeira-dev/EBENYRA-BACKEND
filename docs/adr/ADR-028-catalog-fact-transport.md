# ADR-028 — Kafka transport for catalog facts

- Status: proposed; to be implemented for the sandbox under the Spec 011 authorization, awaiting owner acceptance
- Date: 2026-12-25
- Owner: Danny Sequeira
- Affects: S07, S10, S12 as producers, S14 as the first consumer; `infrastructure/outbox`, a new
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

- **Scope.** A single-node KRaft broker in the development sandbox and the local gate. It is not a production or
  high-availability topology.
- **Producers.** Only S07, S10, S12 and S14 may be relayed; S07 (to S14) and S14 (to S35) are today, S10 and S12 follow. S14 facts
of offers stored before they stated selections are marked delivered and never sent. No financial outbox is enrolled. The legacy `SelectionDefined`
  rows that name a market as their aggregate are never relayed.
- **Topics and order.** One topic per producer, `ebenyra.facts.<producer>.v1`, keyed by tenant and aggregate id, so
  the facts of one aggregate keep their order.
- **Delivery.** At least once, `acks=all`. A relay publishes a committed outbox row and then records it in its own
  `outbox_delivery` table; a crash between the two sends the row again. Rows are chosen by the absence of a delivery
  record, not by a sequence cursor, because a lower sequence can commit after a higher one.
- **Envelope.** The stored fact: identity, producer, type, schema version, aggregate type, id and version, tenant,
  book when the producer has one, payload, and as `record` everything else the producer stored with it, such as
  times, causation, actor and payload hash. Nothing is invented at publication.
- **Consumer.** One record at a time goes through the transactional inbox in the transaction of its effect, and the
  offset is committed to the broker afterwards. The position is therefore the broker's. After a restore of a consumer
  database its group offsets are reset to the earliest record before the service starts; the inbox takes the
  repeats. That recovers what the topic still retains, and retention is not decided. A fact older than what was applied changes nothing. A fact only lowers availability; raising it needs a
  fresh authoritative read. One relay instance per producer is assumed; a second would repeat and could reorder.
- **Conflict.** A fact that contradicts an accepted one is stored as evidence, ends the authority of the event on
  every board, and keeps the event from being put on or published until the projection is rebuilt.
- **Poison.** A fact whose handling keeps failing is retried without limit, logged as an error and blocks its
  partition. No alert exists yet. While it blocks, facts lower nothing, and authority still ages out; a command with
  a fresh owner read can still raise availability. A record that is not a fact of this contract is logged and passed
  over.
- **Access.** An internal listener only, one principal per service and access control lists that let a producer
  write only its topic and a consumer read only what it consumes. Credentials of the sandbox are synthetic.
- **Code boundary.** Broker client classes live in `infrastructure/messaging` only, which the architecture gate
  enforces. Services see neutral records and ports.

## Consequences, risks and rollback

- One more container in the sandbox and the gate. The memory floor of the local gate has to be measured again.
- The client library must not add compression codecs that the executables do not use; facts are sent uncompressed.
- A broker outage delays facts and loses none: the outbox keeps them. Availability never rises because a fact is
  missing, since authority ages out.
- Rollback: stop relays and consumers and remove the broker. Outbox rows and every synchronous read stay.

## Open before the sandbox broker is enabled

Sandbox composition, principals and access control lists, TLS or SASL, alerts for relay backlog, lag, blocked
partitions and quarantine, restore and fault tests, and a relay filter for the legacy rows before S10 is relayed. A
fact consumed before a book's first board command leaves no trace on that board; its authority then ages out.

## Not decided here

Production topology, hosting, encryption in transit between hosts, retention, partition counts, financial outboxes
and any other broker need their own decision.
