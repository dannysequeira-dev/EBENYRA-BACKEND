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

    public OutboxRelay(JdbcClient jdbc, JsonMapper json, FactSink sink) {
        this.jdbc = jdbc;
        this.json = json;
        this.sink = sink;
    }

    private record Pending(Inbox.Fact fact, JsonNode record) {}

    /** Answers how many were sent. A failure stops the batch, so that later facts do not overtake it. */
    public int relay(int limit) {
        List<Pending> pending = jdbc.sql("""
                        SELECT (to_jsonb(o) - 'payload')::text AS record, o.payload::text AS payload
                        FROM outbox_event o
                        WHERE NOT EXISTS (SELECT 1 FROM outbox_delivery d WHERE d.event_id = o.event_id)
                            AND NOT EXISTS (SELECT 1 FROM outbox_exclusion x WHERE x.event_id = o.event_id)
                        ORDER BY o.sequence LIMIT :limit""")
                .param("limit", limit)
                .query((row, n) -> pending(json.readTree(row.getString("record")), row.getString("payload")))
                .list();
        for (Pending next : pending) {
            sink.send(next.fact(), next.record());
            jdbc.sql("INSERT INTO outbox_delivery (event_id) VALUES (:event) ON CONFLICT DO NOTHING")
                    .param("event", next.fact().eventId())
                    .update();
        }
        return pending.size();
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
