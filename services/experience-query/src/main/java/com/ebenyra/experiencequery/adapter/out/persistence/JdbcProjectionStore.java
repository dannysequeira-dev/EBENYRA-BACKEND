package com.ebenyra.experiencequery.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import com.ebenyra.experiencequery.domain.BoardRow;
import com.ebenyra.experiencequery.domain.OfferRow;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Component
public class JdbcProjectionStore implements ProjectionStore {

    /** A renewal counts only for the board revision it names; it extends what the board fact stated. */
    private static final String BOARDS = """
            SELECT b.event_id, b.revision, b.intent, b.sporting_status, b.owner_revision,
                CASE WHEN a.board_revision = b.revision THEN greatest(b.authority_until, a.authority_until)
                    ELSE b.authority_until END AS until
            FROM board b
            LEFT JOIN board_authority a USING (tenant_id, book_id, event_id)
            WHERE b.tenant_id = :tenant AND b.book_id = :book
                AND NOT EXISTS (SELECT 1 FROM distrusted_event d
                    WHERE d.tenant_id = b.tenant_id AND d.book_id = b.book_id AND d.event_id = b.event_id)
            """;

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcProjectionStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public long generationForFacts() {
        return jdbc.sql("SELECT generation FROM projection_state FOR SHARE")
                .query(Long.class)
                .single();
    }

    @Override
    public boolean readable() {
        return "ACTIVE"
                .equals(jdbc.sql("SELECT phase FROM projection_state")
                        .query(String.class)
                        .single());
    }

    @Override
    public long beginRebuild() {
        long generation = jdbc.sql("""
                        UPDATE projection_state SET generation = generation + 1, phase = 'REBUILDING'
                        RETURNING generation""").query(Long.class).single();
        jdbc.sql("DELETE FROM distrusted_event").update();
        return generation;
    }

    @Override
    public void block() {
        jdbc.sql("UPDATE projection_state SET generation = generation + 1, phase = 'BLOCKED'")
                .update();
    }

    @Override
    public boolean whole() {
        return !"REBUILDING"
                .equals(jdbc.sql("SELECT phase FROM projection_state")
                        .query(String.class)
                        .single());
    }

    @Override
    public void clear() {
        jdbc.sql("DELETE FROM board").update();
        jdbc.sql("DELETE FROM board_authority").update();
        jdbc.sql("DELETE FROM offer").update();
    }

    @Override
    public boolean rebuilding(long generation) {
        return jdbc.sql("SELECT generation FROM projection_state FOR UPDATE")
                        .query(Long.class)
                        .single()
                == generation;
    }

    @Override
    public void activate(long generation) {
        jdbc.sql("UPDATE projection_state SET phase = 'ACTIVE' WHERE generation = :generation")
                .param("generation", generation)
                .update();
    }

    @Override
    public void board(Scope scope, BoardRow row) {
        statement(scope, row.eventId(), """
                        INSERT INTO board (tenant_id, book_id, event_id, revision, intent, sporting_status,
                            owner_revision, authority_until)
                        VALUES (:tenant, :book, :event, :revision, :intent, :status, :owner, :until)
                        ON CONFLICT (tenant_id, book_id, event_id) DO UPDATE SET revision = :revision,
                            intent = :intent, sporting_status = :status, owner_revision = :owner,
                            authority_until = :until
                        WHERE board.revision < :revision""")
                .param("revision", row.revision())
                .param("intent", row.intent())
                .param("status", row.sportingStatus())
                .param("owner", row.ownerRevision())
                .param("until", time(row.authorityUntil()), Types.TIMESTAMP)
                .update();
    }

    @Override
    public void authority(Scope scope, UUID eventId, long boardRevision, Instant until) {
        statement(scope, eventId, """
                        INSERT INTO board_authority (tenant_id, book_id, event_id, board_revision, authority_until)
                        VALUES (:tenant, :book, :event, :revision, :until)
                        ON CONFLICT (tenant_id, book_id, event_id) DO UPDATE SET board_revision = :revision,
                            authority_until = :until
                        WHERE (board_authority.board_revision, board_authority.authority_until)
                            < (:revision, :until)""")
                .param("revision", boardRevision)
                .param("until", time(until), Types.TIMESTAMP)
                .update();
    }

    @Override
    public void offer(Scope scope, OfferRow row) {
        statement(scope, row.eventId(), """
                        INSERT INTO offer (tenant_id, book_id, profile_id, market_id, event_id, revision, state,
                            board_revision, generation_id, price_version, market_revision, valid_until, selections)
                        VALUES (:tenant, :book, :profile, :market, :event, :revision, :state, :boardRevision,
                            :generation, :priceVersion, :marketRevision, :until, CAST(:selections AS json))
                        ON CONFLICT (tenant_id, book_id, profile_id, market_id) DO UPDATE SET revision = :revision,
                            state = :state, board_revision = :boardRevision, generation_id = :generation,
                            price_version = :priceVersion, market_revision = :marketRevision, valid_until = :until,
                            selections = CAST(:selections AS json)
                        WHERE offer.revision < :revision""")
                .param("profile", row.profileId())
                .param("market", row.marketId())
                .param("revision", row.revision())
                .param("state", row.state())
                .param("boardRevision", row.boardRevision())
                .param("generation", row.generationId())
                .param("priceVersion", row.priceVersion())
                .param("marketRevision", row.marketRevision())
                .param("until", time(row.validUntil()), Types.TIMESTAMP)
                .param("selections", json.writeValueAsString(row.selections()))
                .update();
    }

    @Override
    public void distrust(Scope scope, UUID eventId) {
        statement(scope, eventId, """
                        INSERT INTO distrusted_event (tenant_id, book_id, event_id) VALUES (:tenant, :book, :event)
                        ON CONFLICT DO NOTHING""").update();
    }

    @Override
    public Optional<BoardRow> find(Scope scope, UUID eventId) {
        return statement(scope, eventId, BOARDS + " AND b.event_id = :event")
                .query((row, n) -> board(row))
                .optional();
    }

    @Override
    public List<BoardRow> visible(Scope scope, List<String> statuses, Instant now, UUID afterEventId, int limit) {
        return jdbc.sql("SELECT * FROM (" + BOARDS + """
                        ) shown WHERE intent = 'ON_BOARD' AND sporting_status IN (:statuses) AND until > :now
                            AND event_id > :after
                        ORDER BY event_id LIMIT :limit""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("statuses", statuses)
                .param("now", time(now))
                .param("after", afterEventId)
                .param("limit", limit)
                .query((row, n) -> board(row))
                .list();
    }

    @Override
    public List<OfferRow> offers(Scope scope, UUID eventId) {
        return statement(scope, eventId, """
                        SELECT event_id, profile_id, market_id, revision, state, board_revision, generation_id,
                            price_version, market_revision, valid_until, selections
                        FROM offer WHERE tenant_id = :tenant AND book_id = :book AND event_id = :event
                        ORDER BY profile_id, market_id""")
                .query((row, n) -> new OfferRow(
                        row.getObject("event_id", UUID.class),
                        row.getObject("profile_id", UUID.class),
                        row.getObject("market_id", UUID.class),
                        row.getLong("revision"),
                        row.getString("state"),
                        row.getLong("board_revision"),
                        row.getObject("generation_id", UUID.class),
                        row.getLong("price_version"),
                        row.getLong("market_revision"),
                        row.getTimestamp("valid_until").toInstant(),
                        json.readValue(row.getString("selections"), new TypeReference<List<OfferRow.Selection>>() {})))
                .list();
    }

    private JdbcClient.StatementSpec statement(Scope scope, UUID eventId, String sql) {
        return jdbc.sql(sql)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("event", eventId);
    }

    private static Timestamp time(Instant at) {
        return at == null ? null : Timestamp.from(at);
    }

    private static BoardRow board(ResultSet row) throws SQLException {
        Timestamp until = row.getTimestamp("until");
        return new BoardRow(
                row.getObject("event_id", UUID.class),
                row.getLong("revision"),
                row.getString("intent"),
                row.getString("sporting_status"),
                row.getInt("owner_revision"),
                until == null ? null : until.toInstant());
    }
}
