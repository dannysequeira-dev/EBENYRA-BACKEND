package com.ebenyra.tradingoperations.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.SuspensionStore;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.Suspension;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcSuspensionStore implements SuspensionStore {

    private final JdbcClient jdbc;

    public JdbcSuspensionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Suspension> find(Scope scope, UUID profileId, UUID marketId) {
        return jdbc.sql("""
                        SELECT version, suspended FROM trading_suspension
                        WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile
                            AND market_id = :market""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", profileId)
                .param("market", marketId)
                .query((row, n) ->
                        new Suspension(profileId, marketId, row.getLong("version"), row.getBoolean("suspended")))
                .optional();
    }

    @Override
    public void history(Scope scope, Suspension changed, String actor, String reason, Attribution by) {
        String sql = "INSERT INTO trading_suspension_history (tenant_id, book_id, profile_id, market_id, version,"
                + " suspended, actor, reason, " + JdbcInstructionStore.Originators.COLUMNS
                + ") VALUES (:tenant, :book, :profile, :market,"
                + " :version, :suspended, :actor, :reason, " + JdbcInstructionStore.Originators.VALUES + ")";
        JdbcInstructionStore.Originators.bind(jdbc.sql(sql), by)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", changed.profileId())
                .param("market", changed.marketId())
                .param("version", changed.version())
                .param("suspended", changed.suspended())
                .param("actor", actor)
                .param("reason", reason)
                .update();
    }

    @Override
    public Optional<String> changedBy(Scope scope, Suspension suspension) {
        return jdbc.sql("""
                        SELECT originator_ref FROM trading_suspension_history
                        WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile
                            AND market_id = :market AND version = :version AND originator_ref IS NOT NULL""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", suspension.profileId())
                .param("market", suspension.marketId())
                .param("version", suspension.version())
                .query(String.class)
                .optional();
    }

    @Override
    public boolean advance(Scope scope, Suspension next) {
        return jdbc.sql("""
                        INSERT INTO trading_suspension AS held (tenant_id, book_id, profile_id, market_id, version,
                            suspended)
                        SELECT :tenant, :book, :profile, :market, :version, :suspended
                        WHERE :version = 1 OR EXISTS (SELECT 1 FROM trading_suspension
                            WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile
                                AND market_id = :market)
                        ON CONFLICT (tenant_id, book_id, profile_id, market_id)
                        DO UPDATE SET version = :version, suspended = :suspended
                        WHERE held.version = :version - 1""")
                        .param("tenant", scope.tenantId())
                        .param("book", scope.bookId())
                        .param("profile", next.profileId())
                        .param("market", next.marketId())
                        .param("version", next.version())
                        .param("suspended", next.suspended())
                        .update()
                == 1;
    }
}
