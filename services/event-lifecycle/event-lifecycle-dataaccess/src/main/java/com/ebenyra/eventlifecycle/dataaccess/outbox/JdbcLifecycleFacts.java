package com.ebenyra.eventlifecycle.dataaccess.outbox;

import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.eventlifecycle.domain.service.dto.message.LifecycleFact;
import com.ebenyra.eventlifecycle.domain.service.ports.output.message.LifecycleFacts;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * The outbox of this service: the durable envelope of a fact, written in the transaction of the change. The fact is
 * tenant scoped, so it carries no book. The relay of ADR-028 reads it.
 */
public final class JdbcLifecycleFacts implements LifecycleFacts {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcLifecycleFacts(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void record(LifecycleFact fact) {
        String payload = json.writeValueAsString(payload(fact));
        jdbc.sql("""
                        INSERT INTO outbox_event (event_id, event_type, schema_version, aggregate_type, aggregate_id,
                            aggregate_version, tenant_id, occurred_at, correlation_id, causation_id, trace_id, actor,
                            producer, idempotency_key, payload, payload_hash)
                        VALUES (:id, :type, 1, 'Event', :aggregate, :version, :tenant, :occurred, :correlation,
                            :causation, :trace, :actor, 'event-lifecycle', :causation, CAST(:payload AS json),
                            :hash)""")
                .param("id", DerivedId.of("event-fact", fact.tenantId(), fact.eventId(), fact.type(), fact.revision()))
                .param("type", fact.type())
                .param("aggregate", fact.eventId())
                .param("version", fact.revision())
                .param("tenant", fact.tenantId())
                .param("occurred", Timestamp.from(fact.occurredAt()))
                .param("correlation", MDC.get(CorrelationFilter.MDC_KEY), java.sql.Types.VARCHAR)
                .param("causation", fact.causationId())
                .param("trace", MDC.get("traceId"), java.sql.Types.VARCHAR)
                .param("actor", fact.actor())
                .param("payload", payload)
                .param("hash", RequestHash.of(payload))
                .update();
    }

    /** Values that do not apply to a fact are omitted, not invented. */
    private static Map<String, Object> payload(LifecycleFact fact) {
        Map<String, Object> payload = new LinkedHashMap<>();
        put(payload, "eventId", fact.eventId());
        put(payload, "revision", fact.revision());
        put(payload, "sportId", fact.sportId());
        put(payload, "competitionId", fact.competitionId());
        put(payload, "seasonId", fact.seasonId());
        put(payload, "previousStatus", fact.previousStatus());
        put(payload, "status", fact.status());
        put(payload, "previousScheduledStart", text(fact.previousScheduledStart()));
        put(payload, "scheduledStart", text(fact.scheduledStart()));
        put(payload, "statusChangedAt", text(fact.statusChangedAt()));
        put(payload, "relationshipId", fact.relationshipId());
        put(payload, "relationshipType", fact.relationshipType());
        put(payload, "sourceEventId", fact.sourceEventId());
        put(payload, "targetEventId", fact.targetEventId());
        return payload;
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    private static void put(Map<String, Object> payload, String name, Object value) {
        if (value != null) {
            payload.put(name, value instanceof UUID id ? id.toString() : value);
        }
    }
}
