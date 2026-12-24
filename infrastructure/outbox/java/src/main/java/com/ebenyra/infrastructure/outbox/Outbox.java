package com.ebenyra.infrastructure.outbox;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Producer-owned transactional outbox. A fact is stored in the same local transaction as the state
 * change. No publisher exists until the broker is introduced (ADR-015); rows are retained.
 *
 * <p>The identifier of a fact is derived from what the fact is (ADR-024 D3), so that the same fact written again,
 * on any instance or after a restore, has the same identifier. It does not cover the payload: a consumer compares the
 * content, because a restored owner can reach the same version with another one. Rows written before this rule keep
 * their random identifiers. A second fact with the same natural key is refused by the database and fails the whole
 * transaction.
 */
public class Outbox implements OutboxWriter {

    private static final int SCHEMA_VERSION = 1;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final String producer;

    public Outbox(JdbcClient jdbc, JsonMapper json, String producer) {
        this.jdbc = jdbc;
        this.json = json;
        this.producer = producer;
    }

    @Override
    public void append(
            Scope scope,
            String eventType,
            String aggregateType,
            UUID aggregateId,
            long aggregateVersion,
            Map<String, Object> payload) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Outbox rows must share the state change transaction");
        }
        jdbc.sql("""
                        INSERT INTO outbox_event (event_id, event_type, schema_version, aggregate_type,
                            aggregate_id, aggregate_version, tenant_id, book_id, correlation_id,
                            producer, payload)
                        VALUES (:eventId, :eventType, :schemaVersion, :aggregateType, :aggregateId,
                            :aggregateVersion, :tenant, :book, :correlationId, :producer,
                            CAST(:payload AS jsonb))""")
                .param("eventId", identityOf(producer, scope, aggregateType, aggregateId, eventType, aggregateVersion))
                .param("eventType", eventType)
                .param("schemaVersion", SCHEMA_VERSION)
                .param("aggregateType", aggregateType)
                .param("aggregateId", aggregateId)
                .param("aggregateVersion", aggregateVersion)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("correlationId", MDC.get(CorrelationFilter.MDC_KEY))
                .param("producer", producer)
                .param("payload", json.writeValueAsString(payload))
                .update();
    }

    /** The identifier of one fact of a producer: its scope, its natural key and the type of its aggregate. */
    public static UUID identityOf(
            String producer,
            Scope scope,
            String aggregateType,
            UUID aggregateId,
            String eventType,
            long aggregateVersion) {
        return DerivedId.of(
                "outbox-fact/1",
                producer,
                scope.tenantId(),
                scope.bookId(),
                aggregateType,
                aggregateId,
                eventType,
                aggregateVersion);
    }
}
