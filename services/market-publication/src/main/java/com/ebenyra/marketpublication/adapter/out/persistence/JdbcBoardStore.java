package com.ebenyra.marketpublication.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.application.port.DueAuthority;
import com.ebenyra.marketpublication.domain.Attribution;
import com.ebenyra.marketpublication.domain.EventBoard;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class JdbcBoardStore implements BoardStore {

    private final JdbcClient jdbc;

    public JdbcBoardStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public EventBoard lock(Scope scope, UUID eventId) {
        statement(scope, eventId, """
                        INSERT INTO event_board (tenant_id, book_id, event_id) VALUES (:tenant, :book, :event)
                        ON CONFLICT DO NOTHING""").update();
        return select(scope, eventId, " FOR UPDATE").orElseThrow();
    }

    @Override
    public Optional<EventBoard> find(Scope scope, UUID eventId) {
        return select(scope, eventId, "");
    }

    @Override
    public Map<UUID, EventBoard> page(Scope scope, UUID afterEventId, int limit) {
        Map<UUID, EventBoard> page = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT event_id, intent, revision, sporting_status, owner_revision, observed_at
                        FROM event_board
                        WHERE tenant_id = :tenant AND book_id = :book AND event_id > :after
                        ORDER BY event_id LIMIT :limit""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("after", afterEventId)
                .param("limit", limit)
                .query((row, n) -> Map.entry(row.getObject("event_id", UUID.class), board(row)))
                .list()
                .forEach(entry -> page.put(entry.getKey(), entry.getValue()));
        return page;
    }

    private Optional<EventBoard> select(Scope scope, UUID eventId, String lock) {
        return statement(scope, eventId, """
                        SELECT intent, revision, sporting_status, owner_revision, observed_at FROM event_board
                        WHERE tenant_id = :tenant AND book_id = :book AND event_id = :event""" + lock)
                .query((row, n) -> board(row))
                .optional();
    }

    @Override
    public int ownerStated(UUID tenantId, UUID eventId, int revision) {
        return jdbc.sql("""
                        INSERT INTO owner_statement AS held (tenant_id, event_id, revision)
                        VALUES (:tenant, :event, :revision)
                        ON CONFLICT (tenant_id, event_id)
                        DO UPDATE SET revision = greatest(held.revision, :revision)
                        RETURNING revision""")
                .param("tenant", tenantId)
                .param("event", eventId)
                .param("revision", revision)
                .query(Integer.class)
                .single();
    }

    @Override
    public List<UUID> books(UUID tenantId, UUID eventId) {
        return jdbc.sql("""
                        SELECT book_id FROM event_board
                        WHERE tenant_id = :tenant AND event_id = :event ORDER BY book_id""")
                .param("tenant", tenantId)
                .param("event", eventId)
                .query(UUID.class)
                .list();
    }

    @Override
    public boolean quarantined(UUID eventId) {
        return contradicted("event-lifecycle", eventId);
    }

    @Override
    public boolean marketQuarantined(UUID marketId) {
        return contradicted("market-catalog", marketId);
    }

    private boolean contradicted(String producer, UUID aggregate) {
        return jdbc.sql("""
                        SELECT count(*) FROM inbox_conflict
                        WHERE consumer = :consumer AND producer = :producer AND aggregate_id = :aggregate""")
                        .param("consumer", JdbcDeliveries.CONSUMER)
                        .param("producer", producer)
                        .param("aggregate", aggregate)
                        .query(Long.class)
                        .single()
                > 0;
    }

    @Override
    public boolean answered(Scope scope, String commandKey) {
        return jdbc.sql("""
                        SELECT count(*) FROM command_receipt
                        WHERE tenant_id = :tenant AND book_id = :book AND command_key = :key""")
                        .param("tenant", scope.tenantId())
                        .param("book", scope.bookId())
                        .param("key", commandKey)
                        .query(Long.class)
                        .single()
                > 0;
    }

    @Override
    public void save(Scope scope, UUID eventId, EventBoard board) {
        statement(scope, eventId, """
                        UPDATE event_board SET intent = :intent, revision = :revision, sporting_status = :status,
                            owner_revision = :owner, observed_at = :observed
                        WHERE tenant_id = :tenant AND book_id = :book AND event_id = :event""")
                .param("intent", board.intent().name())
                .param("revision", board.revision())
                .param("status", board.sportingStatus(), java.sql.Types.VARCHAR)
                .param("owner", board.ownerRevision())
                .param(
                        "observed",
                        board.observedAt() == null ? null : Timestamp.from(board.observedAt()),
                        java.sql.Types.TIMESTAMP)
                .update();
    }

    @Override
    public List<UUID> onBoard(Scope scope, UUID afterEventId, int limit) {
        return jdbc.sql("""
                        SELECT event_id FROM event_board
                        WHERE tenant_id = :tenant AND book_id = :book AND intent = 'ON_BOARD' AND event_id > :after
                        ORDER BY event_id LIMIT :limit""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("after", afterEventId)
                .param("limit", limit)
                .query(UUID.class)
                .list();
    }

    @Override
    public List<DueAuthority> due(Instant statedAfter, Instant statedNotAfter, int limit) {
        return jdbc.sql("""
                        SELECT tenant_id, book_id, event_id FROM event_board
                        WHERE intent = 'ON_BOARD' AND sporting_status IN ('SCHEDULED', 'IN_PROGRESS')
                            AND observed_at > :after AND observed_at <= :notAfter
                        ORDER BY observed_at LIMIT :limit""")
                .param("after", Timestamp.from(statedAfter))
                .param("notAfter", Timestamp.from(statedNotAfter))
                .param("limit", limit)
                .query((row, n) -> new DueAuthority(
                        new Scope(row.getObject("tenant_id", UUID.class), row.getObject("book_id", UUID.class)),
                        row.getObject("event_id", UUID.class)))
                .list();
    }

    @Override
    public List<Scope> scopes() {
        return jdbc.sql("SELECT DISTINCT tenant_id, book_id FROM event_board")
                .query((row, n) ->
                        new Scope(row.getObject("tenant_id", UUID.class), row.getObject("book_id", UUID.class)))
                .list();
    }

    @Override
    public long renewal(Scope scope, UUID eventId) {
        return statement(scope, eventId, """
                        UPDATE event_board SET renewals = renewals + 1
                        WHERE tenant_id = :tenant AND book_id = :book AND event_id = :event RETURNING renewals""").query(Long.class).single();
    }

    @Override
    public void record(Scope scope, UUID eventId, EventBoard board, String actor, String reason, Attribution by) {
        statement(scope, eventId, """
                        INSERT INTO event_board_change (tenant_id, book_id, event_id, revision, intent,
                            sporting_status, owner_revision, actor, reason, originator_kind, originator_ref,
                            decision_id, grant_version)
                        VALUES (:tenant, :book, :event, :revision, :intent, :status, :owner, :actor, :reason,
                            :kind, :originator, :decision, :grant)""")
                .param("revision", board.revision())
                .param("intent", board.intent().name())
                .param("status", board.sportingStatus(), java.sql.Types.VARCHAR)
                .param("owner", board.ownerRevision())
                .param("actor", actor)
                .param("reason", reason)
                .param("kind", by == null ? null : by.kind(), java.sql.Types.VARCHAR)
                .param("originator", by == null ? null : by.reference(), java.sql.Types.VARCHAR)
                .param("decision", by == null ? null : by.decisionId(), java.sql.Types.OTHER)
                .param("grant", by == null ? null : by.grantVersion(), java.sql.Types.BIGINT)
                .update();
    }

    private JdbcClient.StatementSpec statement(Scope scope, UUID eventId, String sql) {
        return jdbc.sql(sql)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("event", eventId);
    }

    private static EventBoard board(ResultSet row) throws SQLException {
        return new EventBoard(
                EventBoard.Intent.valueOf(row.getString("intent")),
                row.getLong("revision"),
                row.getString("sporting_status"),
                row.getInt("owner_revision"),
                row.getTimestamp("observed_at") == null
                        ? null
                        : row.getTimestamp("observed_at").toInstant());
    }
}
