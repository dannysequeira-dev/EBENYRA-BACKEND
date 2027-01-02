package com.ebenyra.marketpublication.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.FenceStore;
import com.ebenyra.marketpublication.domain.Fence;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class JdbcFenceStore implements FenceStore {

    private static final String SELECT = """
            SELECT epoch, version, state FROM book_fence WHERE tenant_id = :tenant AND book_id = :book
            """;

    private final JdbcClient jdbc;

    public JdbcFenceStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Fence> find(Scope scope) {
        return select(scope, SELECT);
    }

    @Override
    public Optional<Fence> lock(Scope scope) {
        return select(scope, SELECT + " FOR UPDATE");
    }

    private Optional<Fence> select(Scope scope, String sql) {
        return jdbc.sql(sql)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query((row, n) ->
                        new Fence(row.getLong("epoch"), row.getLong("version"), "OPEN".equals(row.getString("state"))))
                .optional();
    }

    @Override
    public void save(Scope scope, Fence fence) {
        jdbc.sql("""
                        INSERT INTO book_fence (tenant_id, book_id, epoch, version, state)
                        VALUES (:tenant, :book, :epoch, :version, :state)
                        ON CONFLICT (tenant_id, book_id) DO UPDATE
                        SET epoch = :epoch, version = :version, state = :state, changed_at = now()""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("epoch", fence.epoch())
                .param("version", fence.version())
                .param("state", fence.open() ? "OPEN" : "BLOCKED")
                .update();
    }
}
