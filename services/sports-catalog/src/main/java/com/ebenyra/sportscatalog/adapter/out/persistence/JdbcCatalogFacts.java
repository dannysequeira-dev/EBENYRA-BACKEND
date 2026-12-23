package com.ebenyra.sportscatalog.adapter.out.persistence;

import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.sportscatalog.application.port.CatalogFacts;
import com.ebenyra.sportscatalog.domain.CatalogEntry;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** The outbox of this service. Written in the transaction of the change; nothing relays it yet. */
@Repository
public class JdbcCatalogFacts implements CatalogFacts {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcCatalogFacts(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void record(String type, CatalogEntry entry, int revision, String actor, String causation) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", entry.kind());
        payload.put("id", entry.id());
        payload.put("parentId", entry.parentId());
        payload.put("code", entry.code());
        payload.put("revision", revision);
        payload.put("archived", entry.archived());
        String document = json.writeValueAsString(payload);
        jdbc.sql("""
                        INSERT INTO outbox_event (event_id, event_type, schema_version, aggregate_type, aggregate_id,
                            aggregate_version, tenant_id, correlation_id, causation_id, trace_id, actor, producer,
                            payload, payload_hash)
                        VALUES (:id, :type, 1, :aggregateType, :aggregate, :version, :tenant, :correlation, :causation,
                            :trace, :actor, 'sports-catalog', CAST(:payload AS jsonb), :hash)""")
                .param("id", DerivedId.of("catalog-fact", entry.tenantId(), entry.id(), type, entry.version()))
                .param("type", type)
                .param("aggregateType", entry.kind().name())
                .param("aggregate", entry.id())
                .param("version", entry.version())
                .param("tenant", entry.tenantId())
                .param("correlation", MDC.get(CorrelationFilter.MDC_KEY), java.sql.Types.VARCHAR)
                .param("causation", causation)
                .param("trace", MDC.get("traceId"), java.sql.Types.VARCHAR)
                .param("actor", actor)
                .param("payload", document)
                .param("hash", RequestHash.of(document))
                .update();
    }
}
