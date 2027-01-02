package com.ebenyra.tradingoperations.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.ResponsibilityStore;
import com.ebenyra.tradingoperations.domain.Work;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class JdbcResponsibilityStore implements ResponsibilityStore {

    private final JdbcClient jdbc;

    public JdbcResponsibilityStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Entry> latest(Scope scope, Work work) {
        return statement(scope, work, """
                        SELECT sequence, person, decision_id, cause, digest, reason, recorded_at
                        FROM trading_responsibility
                        WHERE tenant_id = :tenant AND book_id = :book AND kind = :kind AND profile_id = :profile
                            AND event_id = :event AND part = :part AND version = :version
                        ORDER BY sequence DESC LIMIT 1""")
                .query((row, n) -> new Entry(
                        row.getLong("sequence"),
                        row.getString("person"),
                        row.getObject("decision_id", UUID.class),
                        row.getString("cause"),
                        row.getString("digest"),
                        row.getString("reason"),
                        row.getTimestamp("recorded_at").toInstant()))
                .optional();
    }

    @Override
    public boolean claim(Scope scope, Work work, Entry entry) {
        return statement(scope, work, """
                        INSERT INTO trading_responsibility (tenant_id, book_id, kind, profile_id, event_id, part,
                            version, sequence, person, decision_id, cause, digest, reason, recorded_at)
                        VALUES (:tenant, :book, :kind, :profile, :event, :part, :version, :sequence, :person,
                            :decision, :cause, :digest, :reason, :recorded)
                        ON CONFLICT DO NOTHING""")
                        .param("sequence", entry.sequence())
                        .param("person", entry.person(), Types.VARCHAR)
                        .param("decision", entry.decisionId(), Types.OTHER)
                        .param("cause", entry.cause(), Types.VARCHAR)
                        .param("digest", entry.digest(), Types.VARCHAR)
                        .param("reason", entry.reason())
                        .param("recorded", Timestamp.from(entry.recordedAt()))
                        .update()
                == 1;
    }

    private JdbcClient.StatementSpec statement(Scope scope, Work work, String sql) {
        return jdbc.sql(sql)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("kind", work.kind().name())
                .param("profile", work.profileId())
                .param("event", work.eventId())
                .param("part", work.part())
                .param("version", work.version());
    }
}
