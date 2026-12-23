package com.ebenyra.sportscatalog.adapter.out.persistence;

import com.ebenyra.common.domain.identity.DerivedId;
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
    public void record(String type, CatalogEntry entry, int revision, String actor) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", entry.kind());
        payload.put("id", entry.id());
        payload.put("parentId", entry.parentId());
        payload.put("code", entry.code());
        payload.put("revision", revision);
        payload.put("archived", entry.archived());
        jdbc.sql("""
                        INSERT INTO outbox_event (event_id, event_type, schema_version, aggregate_type, aggregate_id,
                            aggregate_version, tenant_id, correlation_id, actor, producer, payload)
                        VALUES (:id, :type, 1, :aggregateType, :aggregate, :version, :tenant, :correlation, :actor,
                            'sports-catalog', CAST(:payload AS jsonb))""")
                .param("id", DerivedId.of("catalog-fact", entry.tenantId(), entry.id(), type, entry.version()))
                .param("type", type)
                .param("aggregateType", entry.kind().name())
                .param("aggregate", entry.id())
                .param("version", entry.version())
                .param("tenant", entry.tenantId())
                .param("correlation", MDC.get(CorrelationFilter.MDC_KEY), java.sql.Types.VARCHAR)
                .param("actor", actor)
                .param("payload", json.writeValueAsString(payload))
                .update();
    }
}
