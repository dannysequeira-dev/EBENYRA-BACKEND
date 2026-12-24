package com.ebenyra.pricingengine.dataaccess.price.adapters;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.pricingengine.dataaccess.price.entities.PolicyRow;
import com.ebenyra.pricingengine.dataaccess.price.mappers.PriceRowMapper;
import com.ebenyra.pricingengine.domain.service.dto.response.PolicyView;
import com.ebenyra.pricingengine.domain.service.ports.dataaccess.PolicyRepository;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

public final class JdbcPolicyRepository implements PolicyRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcPolicyRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<PolicyView> current(Scope scope) {
        return jdbc.sql("""
                        SELECT content FROM pricing_policy WHERE tenant_id = :tenant AND book_id = :book
                        ORDER BY version DESC LIMIT 1""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query((row, n) -> PriceRowMapper.policy(json.readValue(row.getString("content"), PolicyRow.class)))
                .optional();
    }

    @Override
    public boolean append(Scope scope, PolicyView policy, String actor, String reason) {
        return jdbc.sql("""
                        INSERT INTO pricing_policy (tenant_id, book_id, version, content, actor, reason)
                        VALUES (:tenant, :book, :version, CAST(:content AS json), :actor, :reason)
                        ON CONFLICT DO NOTHING""")
                        .param("tenant", scope.tenantId())
                        .param("book", scope.bookId())
                        .param("version", policy.version())
                        .param("content", json.writeValueAsString(PriceRowMapper.row(policy)))
                        .param("actor", actor)
                        .param("reason", reason)
                        .update()
                == 1;
    }
}
