package com.ebenyra.infrastructure.outbox;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends the facts of this producer that have neither a delivery nor an exclusion record, in the order in which they were written, and
 * records each one after the sink accepted it (ADR-028). A crash between the two sends a fact again. Rows are chosen
 * by the missing record and not by a cursor, because a lower sequence can commit after a higher one.
 */
public class OutboxRelay {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final FactSink sink;
    private final String select;
    private final String record;

    private static final String PENDING = """
            SELECT (to_jsonb(o) - 'payload')::text AS record, o.payload::text AS payload
            FROM outbox_event o
            WHERE NOT EXISTS (SELECT 1 FROM outbox_delivery d WHERE d.event_id = o.event_id)
                AND NOT EXISTS (SELECT 1 FROM outbox_exclusion x WHERE x.event_id = o.event_id)
            AND o.sequence > :after
            ORDER BY o.sequence LIMIT :limit""";

    public OutboxRelay(JdbcClient jdbc, JsonMapper json, FactSink sink) {
        this(
                jdbc,
                json,
                sink,
                PENDING,
                "INSERT INTO outbox_delivery (event_id) VALUES (:event) ON CONFLICT DO NOTHING");
    }

    private OutboxRelay(JdbcClient jdbc, JsonMapper json, FactSink sink, String select, String record) {
        this.jdbc = jdbc;
        this.json = json;
        this.sink = sink;
        this.select = select;
        this.record = record;
    }

    /**
     * The invalidations of this producer, which the publication service has to acknowledge one by one (ADR-028). The
     * record of it is separate, so that relaying the same facts through a broker does not count.
     */
    public static OutboxRelay invalidations(JdbcClient jdbc, JsonMapper json, FactSink sink, List<String> types) {
        if (types.isEmpty() || !types.stream().allMatch(type -> type.matches("[A-Za-z]{1,80}"))) {
            throw new IllegalStateException("The invalidating fact types are required");
        }
        String listed = "'" + String.join("','", types) + "'";
        return new OutboxRelay(
                jdbc,
                json,
                sink,
                "SELECT (to_jsonb(o) - 'payload')::text AS record, o.payload::text AS payload"
                        + " FROM outbox_event o WHERE o.event_type IN (" + listed + ")"
                        + " AND NOT EXISTS (SELECT 1 FROM outbox_invalidation a WHERE a.event_id = o.event_id)"
                        + " AND o.sequence > :after ORDER BY o.sequence LIMIT :limit",
                "INSERT INTO outbox_invalidation (event_id) VALUES (:event) ON CONFLICT DO NOTHING");
    }

    private record Pending(Inbox.Fact fact, JsonNode record) {}

    /** Answers how many were sent. A failure stops the batch, so that later facts do not overtake it. */
    public int relay(int limit) {
        List<Pending> pending = pending(0, limit);
        pending.forEach(this::deliver);
        return pending.size();
    }

    /**
     * For facts that do not depend on each other: every unsent one is tried, whatever fails before it.
     *
     * @throws IllegalStateException when any was not accepted, after all were tried
     */
    public int relayEach(int page) {
        int sent = 0;
        RuntimeException first = null;
        long after = 0;
        for (List<Pending> next = pending(after, page); !next.isEmpty(); next = pending(after, page)) {
            for (Pending fact : next) {
                after = fact.record().path("sequence").asLong();
                try {
                    deliver(fact);
                    sent++;
                } catch (RuntimeException failed) {
                    first = first == null ? failed : first;
                }
            }
        }
        if (first != null) {
            throw new IllegalStateException("Some facts were not accepted", first);
        }
        return sent;
    }

    private List<Pending> pending(long after, int limit) {
        return jdbc.sql(select)
                .param("after", after)
                .param("limit", limit)
                .query((row, n) -> pending(json.readTree(row.getString("record")), row.getString("payload")))
                .list();
    }

    private void deliver(Pending next) {
        sink.send(next.fact(), next.record());
        jdbc.sql(record).param("event", next.fact().eventId()).update();
    }

    /** How many facts of the given types have no acknowledgement. */
    public long unacknowledged() {
        return jdbc.sql("SELECT count(*) FROM (" + select + ") unsent")
                .param("after", 0)
                .param("limit", Integer.MAX_VALUE)
                .query(Long.class)
                .single();
    }

    /** A tenant-wide producer has no book column. */
    private Pending pending(JsonNode record, String payload) {
        String book = record.path("book_id").asString(null);
        return new Pending(
                new Inbox.Fact(
                        UUID.fromString(record.path("event_id").asString("")),
                        record.path("producer").asString(""),
                        record.path("event_type").asString(""),
                        record.path("schema_version").asInt(),
                        record.path("aggregate_type").asString(""),
                        UUID.fromString(record.path("aggregate_id").asString("")),
                        record.path("aggregate_version").asLong(),
                        UUID.fromString(record.path("tenant_id").asString("")),
                        book == null ? null : UUID.fromString(book),
                        json.readTree(payload)),
                record);
    }
}
