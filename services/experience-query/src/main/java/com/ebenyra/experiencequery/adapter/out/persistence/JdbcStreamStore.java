package com.ebenyra.experiencequery.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.StreamStore;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class JdbcStreamStore implements StreamStore {

    /** How many entries of a book are kept; a client further behind reads the view again. */
    static final int RETAINED = 10_000;

    private final JdbcClient jdbc;

    JdbcStreamStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The head row stays locked until the change commits, so that sequence order is the order of commits. Nothing is
     * appended while the view is closed: opening it again starts another epoch.
     */
    void append(Scope scope, UUID eventId, boolean wasVisible) {
        jdbc.sql("""
                        WITH head AS (
                            INSERT INTO stream_head (tenant_id, book_id, epoch, last_sequence)
                            SELECT :tenant, :book, gen_random_uuid(), 1
                            WHERE (SELECT phase FROM projection_state) = 'ACTIVE'
                            ON CONFLICT (tenant_id, book_id)
                                DO UPDATE SET last_sequence = stream_head.last_sequence + 1
                            RETURNING last_sequence),
                        dropped AS (
                            DELETE FROM stream_entry WHERE tenant_id = :tenant AND book_id = :book
                                AND sequence <= (SELECT last_sequence FROM head) - :retained)
                        INSERT INTO stream_entry (tenant_id, book_id, sequence, event_id, was_visible)
                        SELECT :tenant, :book, last_sequence, :event, :was FROM head""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("retained", RETAINED)
                .param("event", eventId)
                .param("was", wasVisible)
                .update();
    }

    @Override
    public Optional<Head> head(Scope scope) {
        return jdbc.sql("SELECT epoch, last_sequence FROM stream_head WHERE tenant_id = :tenant AND book_id = :book")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query((row, n) -> new Head(
                        row.getObject("epoch", UUID.class),
                        row.getLong("last_sequence"),
                        Math.max(0, row.getLong("last_sequence") - RETAINED)))
                .optional();
    }

    @Override
    public List<Entry> after(Scope scope, long sequence, int limit) {
        return jdbc.sql("""
                        SELECT sequence, event_id, was_visible FROM stream_entry
                        WHERE tenant_id = :tenant AND book_id = :book AND sequence > :after
                        ORDER BY sequence LIMIT :limit""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("after", sequence)
                .param("limit", limit)
                .query((row, n) -> new Entry(
                        row.getLong("sequence"), row.getObject("event_id", UUID.class), row.getBoolean("was_visible")))
                .list();
    }

    @Override
    public void open(Scope scope) {
        jdbc.sql("""
                        INSERT INTO stream_head (tenant_id, book_id, epoch, last_sequence)
                        VALUES (:tenant, :book, gen_random_uuid(), 0) ON CONFLICT DO NOTHING""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .update();
    }

    @Override
    public void restart() {
        jdbc.sql("UPDATE stream_head SET epoch = gen_random_uuid(), swept_until = now()")
                .update();
        jdbc.sql("DELETE FROM stream_entry").update();
    }

    @Override
    public void lapsed(Scope scope, Instant until) {
        // The head is locked first, as every append does, so that nothing lapses twice.
        Optional<Instant> since = jdbc.sql("""
                        SELECT swept_until FROM stream_head
                        WHERE tenant_id = :tenant AND book_id = :book FOR UPDATE""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query((row, n) -> row.getTimestamp("swept_until").toInstant())
                .optional();
        if (since.isEmpty() || !since.get().isBefore(until)) {
            return;
        }
        jdbc.sql("""
                        UPDATE stream_head SET swept_until = :until
                        WHERE tenant_id = :tenant AND book_id = :book""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("until", Timestamp.from(until))
                .update();
        jdbc.sql("""
                        SELECT b.event_id FROM board b
                        LEFT JOIN board_authority a USING (tenant_id, book_id, event_id)
                        WHERE b.tenant_id = :tenant AND b.book_id = :book AND b.intent = 'ON_BOARD'
                            AND CASE WHEN a.board_revision = b.revision
                                THEN greatest(b.authority_until, a.authority_until)
                                ELSE b.authority_until END > :since
                            AND CASE WHEN a.board_revision = b.revision
                                THEN greatest(b.authority_until, a.authority_until)
                                ELSE b.authority_until END <= :until
                        UNION
                        SELECT event_id FROM offer
                        WHERE tenant_id = :tenant AND book_id = :book
                            AND valid_until > :since AND valid_until <= :until""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("since", Timestamp.from(since.get()))
                .param("until", Timestamp.from(until))
                .query(UUID.class)
                .list()
                // Told as something that was shown: what lapses had been.
                .forEach(event -> append(scope, event, true));
    }
}
