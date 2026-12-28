package com.ebenyra.experiencequery.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.SessionStore;
import com.ebenyra.experiencequery.domain.RealtimeSession;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcSessionStore implements SessionStore {

    private static final String COLUMNS =
            "id, tenant_id, book_id, caller, credential_sha256, expires_at, revoked_at, audience";

    private final JdbcClient jdbc;

    public JdbcSessionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void open(RealtimeSession session, String ticket, Instant ticketExpiresAt) {
        jdbc.sql("""
                        INSERT INTO realtime_session
                            (id, tenant_id, book_id, caller, credential_sha256, ticket_sha256, ticket_expires_at,
                             expires_at, audience)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(
                        session.id(),
                        session.scope().tenantId(),
                        session.scope().bookId(),
                        session.caller(),
                        session.credentialSha256(),
                        sha256(ticket),
                        Timestamp.from(ticketExpiresAt),
                        Timestamp.from(session.expiresAt()),
                        session.audience().name())
                .update();
    }

    @Override
    public int live(Scope scope, String caller, Instant now) {
        return jdbc.sql("""
                        SELECT count(*) FROM realtime_session
                        WHERE tenant_id = ? AND book_id = ? AND caller = ? AND expires_at > ? AND revoked_at IS NULL
                          AND (redeemed_at IS NOT NULL OR ticket_expires_at > ?)""")
                .params(scope.tenantId(), scope.bookId(), caller, Timestamp.from(now), Timestamp.from(now))
                .query(Integer.class)
                .single();
    }

    @Override
    public Optional<RealtimeSession> redeem(String ticket, Instant now) {
        return jdbc.sql("UPDATE realtime_session SET redeemed_at = ? WHERE ticket_sha256 = ? AND redeemed_at IS NULL"
                        + " AND revoked_at IS NULL AND ticket_expires_at > ? RETURNING " + COLUMNS)
                .params(Timestamp.from(now), sha256(ticket), Timestamp.from(now))
                .query(JdbcSessionStore::session)
                .optional();
    }

    @Override
    public Optional<RealtimeSession> find(UUID id) {
        // Only a session whose ticket was used is one.
        return jdbc.sql("SELECT " + COLUMNS + " FROM realtime_session WHERE id = ? AND redeemed_at IS NOT NULL")
                .param(id)
                .query(JdbcSessionStore::session)
                .optional();
    }

    @Override
    public boolean revoke(UUID id, Scope scope, String caller, RealtimeSession.Audience audience, Instant now) {
        return jdbc.sql("""
                        UPDATE realtime_session SET revoked_at = coalesce(revoked_at, ?)
                        WHERE id = ? AND tenant_id = ? AND book_id = ? AND caller = ?
                          AND audience = ?""")
                        .params(Timestamp.from(now), id, scope.tenantId(), scope.bookId(), caller, audience.name())
                        .update()
                == 1;
    }

    @Override
    public void removeEnded(Instant now) {
        jdbc.sql("DELETE FROM realtime_session WHERE expires_at <= ?")
                .param(Timestamp.from(now))
                .update();
    }

    private static RealtimeSession session(ResultSet row, int number) throws SQLException {
        Timestamp revoked = row.getTimestamp("revoked_at");
        return new RealtimeSession(
                row.getObject("id", UUID.class),
                new Scope(row.getObject("tenant_id", UUID.class), row.getObject("book_id", UUID.class)),
                row.getString("caller"),
                row.getString("credential_sha256"),
                row.getTimestamp("expires_at").toInstant(),
                revoked == null ? null : revoked.toInstant(),
                RealtimeSession.Audience.valueOf(row.getString("audience")));
    }

    private static String sha256(String secret) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", impossible);
        }
    }
}
