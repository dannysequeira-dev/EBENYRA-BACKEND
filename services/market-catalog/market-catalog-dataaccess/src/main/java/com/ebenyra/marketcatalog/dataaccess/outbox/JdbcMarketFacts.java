package com.ebenyra.marketcatalog.dataaccess.outbox;

import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.marketcatalog.domain.service.dto.message.MarketFact;
import com.ebenyra.marketcatalog.domain.service.ports.output.message.MarketFacts;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/** The outbox of this service, written in the transaction of the change. The relay sends it on (ADR-028). */
public final class JdbcMarketFacts implements MarketFacts {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcMarketFacts(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void record(MarketFact fact) {
        // Only selections have a subject. Each is its own aggregate, so that the natural key names one fact (RB-7).
        boolean selection = !fact.subject().isEmpty();
        String aggregateType = selection ? "MarketSelection" : fact.aggregateType();
        UUID aggregateId = selection
                ? DerivedId.of("market-selection", fact.tenantId(), fact.aggregateId(), fact.subject())
                : fact.aggregateId();
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("id", aggregateId);
        values.put("version", fact.aggregateVersion());
        if (fact.eventId() != null) {
            values.put("eventId", fact.eventId());
            values.put("marketTypeId", fact.marketTypeId());
            values.put("periodCode", fact.periodCode());
            values.put("specifierKey", fact.specifierKey());
        }
        if (fact.templateRevision() != null) {
            values.put("activeRevision", fact.templateRevision());
            values.put("archived", fact.archived());
        }
        if (selection) {
            values.put("selectionKey", fact.subject());
            values.put("marketId", fact.aggregateId());
            values.put("marketRevision", fact.aggregateVersion());
        }
        String payload = json.writeValueAsString(values);
        jdbc.sql("""
                        INSERT INTO outbox_event (event_id, event_type, schema_version, aggregate_type, aggregate_id,
                            aggregate_version, subject, tenant_id, occurred_at, correlation_id, causation_id,
                            trace_id, actor, producer, idempotency_key, payload, payload_hash)
                        VALUES (:id, :type, :schema, :aggregateType, :aggregate, :version, :subject, :tenant, :occurred,
                            :correlation, :causation, :trace, :actor, 'market-catalog', :causation,
                            CAST(:payload AS json), :hash)""")
                .param(
                        "id",
                        DerivedId.of(
                                "market-fact",
                                fact.tenantId(),
                                aggregateId,
                                fact.type(),
                                fact.aggregateVersion(),
                                fact.subject()))
                .param("type", fact.type())
                .param("schema", selection ? 2 : 1)
                .param("aggregateType", aggregateType)
                .param("aggregate", aggregateId)
                .param("version", fact.aggregateVersion())
                .param("subject", fact.subject())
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
}
