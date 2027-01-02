package com.ebenyra.tradingoperations.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.LineProfileStore;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.LineProfile;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class JdbcLineProfileStore implements LineProfileStore {

    private static final String COLUMNS = "profile_id, kind, name, version, active, actor, reason, recorded_at";

    private final JdbcClient jdbc;

    public JdbcLineProfileStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void orderChanges(Scope scope) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('line-profiles:' || :tenant || ':' || :book, 0))")
                .param("tenant", scope.tenantId().toString())
                .param("book", scope.bookId().toString())
                .query((row, n) -> 0)
                .single();
    }

    @Override
    public Optional<LineProfile> latest(Scope scope, UUID profileId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                         FROM trading_line_profile
                        WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile
                        ORDER BY version DESC LIMIT 1""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", profileId)
                .query((row, n) -> profile(row))
                .optional();
    }

    @Override
    public List<LineProfile> all(Scope scope) {
        return jdbc.sql("SELECT DISTINCT ON (profile_id) " + COLUMNS + """
                         FROM trading_line_profile
                        WHERE tenant_id = :tenant AND book_id = :book
                        ORDER BY profile_id, version DESC""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query((row, n) -> profile(row))
                .list();
    }

    @Override
    public void add(Scope scope, LineProfile profile, Attribution by) {
        JdbcInstructionStore.Originators.bind(jdbc.sql("""
                        INSERT INTO trading_line_profile (tenant_id, book_id, profile_id, version, kind, name, active,
                            actor, reason, recorded_at, originator_kind, originator_ref, decision_id, grant_version)
                        VALUES (:tenant, :book, :profile, :version, :kind, :name, :active, :actor, :reason, :recorded, :originatorKind,
                            :originatorRef, :decisionId, :grantVersion)"""), by)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", profile.profileId())
                .param("version", profile.version())
                .param("kind", profile.kind().name())
                .param("name", profile.name())
                .param("active", profile.active())
                .param("actor", profile.actor())
                .param("reason", profile.reason())
                .param("recorded", Timestamp.from(profile.recordedAt()))
                .update();
    }

    private static LineProfile profile(ResultSet row) throws SQLException {
        return new LineProfile(
                row.getObject("profile_id", UUID.class),
                LineProfile.Kind.valueOf(row.getString("kind")),
                row.getString("name"),
                row.getLong("version"),
                row.getBoolean("active"),
                row.getString("actor"),
                row.getString("reason"),
                row.getTimestamp("recorded_at").toInstant());
    }
}
