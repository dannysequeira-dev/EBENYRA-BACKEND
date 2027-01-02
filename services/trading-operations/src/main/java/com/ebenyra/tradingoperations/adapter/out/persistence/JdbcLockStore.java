package com.ebenyra.tradingoperations.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.LockStore;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.Lock;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class JdbcLockStore implements LockStore {

    private final JdbcClient jdbc;

    public JdbcLockStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Lock> latest(Scope scope, UUID profileId, UUID marketId) {
        return jdbc.sql("""
                        SELECT event_id, revision, locked, locked_until, actor, reason, recorded_at FROM trading_lock
                        WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile
                            AND market_id = :market
                        ORDER BY revision DESC LIMIT 1""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", profileId)
                .param("market", marketId)
                .query((row, n) -> {
                    Timestamp until = row.getTimestamp("locked_until");
                    return new Lock(
                            profileId,
                            row.getObject("event_id", UUID.class),
                            marketId,
                            row.getLong("revision"),
                            row.getBoolean("locked"),
                            until == null ? null : until.toInstant(),
                            row.getString("actor"),
                            row.getString("reason"),
                            row.getTimestamp("recorded_at").toInstant());
                })
                .optional();
    }

    @Override
    public void add(Scope scope, Lock lock, Attribution by) {
        JdbcInstructionStore.Originators.bind(jdbc.sql("""
                        INSERT INTO trading_lock (tenant_id, book_id, profile_id, event_id, market_id, revision, locked,
                            locked_until, actor, reason, recorded_at, originator_kind, originator_ref, decision_id,
                            grant_version)
                        VALUES (:tenant, :book, :profile, :event, :market, :revision, :locked, :until, :actor, :reason,
                            :recorded, :originatorKind, :originatorRef, :decisionId, :grantVersion)"""), by)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", lock.profileId())
                .param("event", lock.eventId())
                .param("market", lock.marketId())
                .param("revision", lock.revision())
                .param("locked", lock.locked())
                .param("until", lock.lockedUntil() == null ? null : Timestamp.from(lock.lockedUntil()), Types.TIMESTAMP)
                .param("actor", lock.actor())
                .param("reason", lock.reason())
                .param("recorded", Timestamp.from(lock.recordedAt()))
                .update();
    }
}
