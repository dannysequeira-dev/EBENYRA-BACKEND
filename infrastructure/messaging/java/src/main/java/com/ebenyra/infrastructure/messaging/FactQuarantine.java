package com.ebenyra.infrastructure.messaging;

import java.nio.charset.StandardCharsets;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The records that a consumer could not apply, kept as evidence in its own database (ADR-028). */
class FactQuarantine {

    private final JdbcClient jdbc;

    FactQuarantine(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** A record met again after a restart is kept once. */
    void keep(
            String consumer,
            String topicId,
            int partition,
            long offset,
            String eventId,
            String scope,
            String reason,
            String record) {
        jdbc.sql("""
                        INSERT INTO fact_quarantine
                            (consumer, topic_id, partition_no, offset_no, event_id, scope, reason, record)
                        VALUES (:consumer, :topic, :partition, :offset, :event, :scope, :reason, :record)
                        ON CONFLICT DO NOTHING""")
                .param("consumer", consumer)
                .param("topic", topicId)
                .param("partition", partition)
                .param("offset", offset)
                .param("event", eventId)
                .param("scope", scope)
                .param("reason", reason)
                .param("record", record.getBytes(StandardCharsets.UTF_8))
                .update();
    }
}
