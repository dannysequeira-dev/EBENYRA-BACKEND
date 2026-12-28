package com.ebenyra.experiencequery.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.TickerStore;
import com.ebenyra.experiencequery.domain.TickerEntry;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class JdbcTickerStore implements TickerStore {

    private static final int MAX_PAGE_BYTES = 524_288;

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcTickerStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void lock(Scope scope) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('ticker:' || :tenant || ':' || :book, 0))")
                .param("tenant", scope.tenantId().toString())
                .param("book", scope.bookId().toString())
                .query((row, n) -> 0)
                .single();
    }

    @Override
    public long append(Scope scope, TickerEntry entry) {
        return statement(scope, """
                        INSERT INTO ticker_entry (tenant_id, book_id, kind, content)
                        VALUES (:tenant, :book, :kind, CAST(:content AS json)) RETURNING sequence""")
                .param("kind", entry.kind().name())
                .param("content", json.writeValueAsString(entry))
                .query(Long.class)
                .single();
    }

    @Override
    public Optional<Published> published(Scope scope, UUID profileId, UUID marketId) {
        return statement(scope, """
                        SELECT content FROM ticker_published
                        WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile
                            AND market_id = :market""")
                .param("profile", profileId)
                .param("market", marketId)
                .query((row, n) -> json.readValue(row.getString("content"), Published.class))
                .optional();
    }

    @Override
    public void keepPublished(Scope scope, UUID profileId, UUID marketId, Published published) {
        statement(scope, """
                        INSERT INTO ticker_published (tenant_id, book_id, profile_id, market_id, content)
                        VALUES (:tenant, :book, :profile, :market, CAST(:content AS json))
                        ON CONFLICT (tenant_id, book_id, profile_id, market_id)
                            DO UPDATE SET content = CAST(:content AS json)""")
                .param("profile", profileId)
                .param("market", marketId)
                .param("content", json.writeValueAsString(published))
                .update();
    }

    @Override
    public boolean take(Scope scope, UUID instructionId, String state, Instant recordedByOwner) {
        return statement(scope, """
                        INSERT INTO ticker_taken (tenant_id, book_id, instruction_id, state, recorded_at)
                        VALUES (:tenant, :book, :instruction, :state, :recorded) ON CONFLICT DO NOTHING""")
                        .param("recorded", Timestamp.from(recordedByOwner), Types.TIMESTAMP)
                        .param("instruction", instructionId)
                        .param("state", state)
                        .update()
                == 1;
    }

    @Override
    public Optional<Origin> origin(Scope scope, UUID generationId) {
        return statement(scope, """
                        SELECT content FROM ticker_origin
                        WHERE tenant_id = :tenant AND book_id = :book AND generation_id = :generation""")
                .param("generation", generationId)
                .query((row, n) -> json.readValue(row.getString("content"), Origin.class))
                .optional();
    }

    @Override
    public void keepOrigin(Scope scope, UUID generationId, Origin origin) {
        statement(scope, """
                        INSERT INTO ticker_origin (tenant_id, book_id, generation_id, content)
                        VALUES (:tenant, :book, :generation, CAST(:content AS json)) ON CONFLICT DO NOTHING""")
                .param("generation", generationId)
                .param("content", json.writeValueAsString(origin))
                .update();
    }

    @Override
    public void await(Scope scope, UUID generationId, Awaiting awaiting) {
        statement(scope, """
                        INSERT INTO ticker_awaiting (tenant_id, book_id, generation_id, sequence, event_id, profile_id,
                            market_id)
                        VALUES (:tenant, :book, :generation, :sequence, :event, :profile, :market)""")
                .param("generation", generationId)
                .param("sequence", awaiting.sequence())
                .param("event", awaiting.eventId())
                .param("profile", awaiting.profileId())
                .param("market", awaiting.marketId())
                .update();
    }

    @Override
    public List<Awaiting> claim(Scope scope, UUID generationId) {
        return statement(scope, """
                        DELETE FROM ticker_awaiting
                        WHERE tenant_id = :tenant AND book_id = :book AND generation_id = :generation
                        RETURNING sequence, event_id, profile_id, market_id""")
                .param("generation", generationId)
                .query((row, n) -> new Awaiting(
                        row.getLong("sequence"),
                        row.getObject("event_id", UUID.class),
                        row.getObject("profile_id", UUID.class),
                        row.getObject("market_id", UUID.class)))
                .list();
    }

    @Override
    public Stream stream(Scope scope) {
        return statement(scope, """
                        SELECT epoch, pruned_through FROM ticker_stream WHERE tenant_id = :tenant AND book_id = :book""")
                .query((row, n) -> new Stream(row.getLong("epoch"), row.getLong("pruned_through")))
                .optional()
                .orElse(new Stream(1, 0));
    }

    @Override
    public List<TickerEntry> after(Scope scope, long sequence, int limit) {
        return statement(scope, """
                        SELECT sequence, content FROM ticker_entry
                        WHERE tenant_id = :tenant AND book_id = :book AND sequence > :after
                        ORDER BY sequence LIMIT :limit""")
                .param("after", sequence)
                .param("limit", limit)
                .query((row, n) -> entry(row))
                .list()
                .stream()
                .limit(fitting(scope, sequence, limit))
                .toList();
    }

    @Override
    public List<TickerEntry> newest(Scope scope, int limit) {
        return statement(scope, """
                        SELECT sequence, content FROM (
                            SELECT sequence, content FROM ticker_entry
                            WHERE tenant_id = :tenant AND book_id = :book
                            ORDER BY sequence DESC LIMIT :limit) newest
                        ORDER BY sequence""")
                .param("limit", limit)
                .query((row, n) -> entry(row))
                .list();
    }

    @Override
    public void prune(Scope scope, int keep, Instant remembered) {
        for (String table : List.of("ticker_taken", "ticker_origin", "ticker_awaiting")) {
            statement(
                            scope,
                            "DELETE FROM " + table
                                    + " WHERE tenant_id = :tenant AND book_id = :book AND recorded_at < :before"
                                    + ("ticker_taken".equals(table)
                                            ? " AND recorded_at < (SELECT read_from FROM ticker_position"
                                                    + " WHERE tenant_id = :tenant AND book_id = :book)"
                                            : ""))
                    .param("before", Timestamp.from(remembered), Types.TIMESTAMP)
                    .update();
        }
        Optional<Long> last =
                statement(scope, """
                        SELECT sequence FROM ticker_entry WHERE tenant_id = :tenant AND book_id = :book
                        ORDER BY sequence DESC OFFSET :keep LIMIT 1""").param("keep", keep).query(Long.class).optional();
        if (last.isEmpty()) {
            return;
        }
        statement(scope, """
                        DELETE FROM ticker_entry
                        WHERE tenant_id = :tenant AND book_id = :book AND sequence <= :through""").param("through", last.get()).update();
        statement(scope, """
                        INSERT INTO ticker_stream (tenant_id, book_id, epoch, pruned_through)
                        VALUES (:tenant, :book, 1, :through)
                        ON CONFLICT (tenant_id, book_id) DO UPDATE SET pruned_through = :through""").param("through", last.get()).update();
    }

    @Override
    public void restart(Scope scope) {
        statement(scope, """
                        INSERT INTO ticker_stream (tenant_id, book_id, epoch, pruned_through)
                        VALUES (:tenant, :book, :epoch, 0)
                        ON CONFLICT (tenant_id, book_id) DO UPDATE SET epoch = :epoch""")
                // Never one used before, also not after a restore.
                .param("epoch", java.util.concurrent.ThreadLocalRandom.current().nextLong(2, Long.MAX_VALUE))
                .update();
        statement(scope, "DELETE FROM ticker_published WHERE tenant_id = :tenant AND book_id = :book")
                .update();
        statement(scope, """
                        INSERT INTO ticker_published (tenant_id, book_id, profile_id, market_id, content)
                        SELECT tenant_id, book_id, profile_id, market_id, json_build_object(
                            'priceVersion', price_version, 'state', state, 'line', line, 'odds', selections)
                        FROM offer WHERE tenant_id = :tenant AND book_id = :book""").update();
    }

    @Override
    public Optional<Instant> succeededAt(Scope scope) {
        return statement(scope, """
                        SELECT succeeded_at FROM ticker_position WHERE tenant_id = :tenant AND book_id = :book""")
                .query((row, n) -> row.getTimestamp("succeeded_at").toInstant())
                .optional()
                .filter(at -> at.isAfter(Instant.EPOCH));
    }

    /** How many entries after the sequence stay within what the gateway takes, at least one. */
    private long fitting(Scope scope, long sequence, int limit) {
        return statement(scope, """
                        SELECT greatest(1, count(*) FILTER (WHERE total <= :bytes)) FROM (
                            SELECT sum(octet_length(content::text)) OVER (ORDER BY sequence) AS total FROM (
                                SELECT sequence, content FROM ticker_entry
                                WHERE tenant_id = :tenant AND book_id = :book AND sequence > :after
                                ORDER BY sequence LIMIT :limit) page) sizes""")
                .param("bytes", MAX_PAGE_BYTES)
                .param("after", sequence)
                .param("limit", limit)
                .query(Long.class)
                .single();
    }

    private TickerEntry entry(java.sql.ResultSet row) throws java.sql.SQLException {
        return json.readValue(row.getString("content"), TickerEntry.class).at(row.getLong("sequence"));
    }

    @Override
    public Optional<Instant> readFrom(Scope scope) {
        return statement(scope, """
                        SELECT read_from FROM ticker_position WHERE tenant_id = :tenant AND book_id = :book""")
                .query((row, n) -> row.getTimestamp("read_from").toInstant())
                .optional();
    }

    @Override
    public void readUpTo(Scope scope, Instant from) {
        // No read has succeeded until one reaches the end; the epoch says so.
        statement(scope, """
                        INSERT INTO ticker_position (tenant_id, book_id, read_from, succeeded_at)
                        VALUES (:tenant, :book, :from, 'epoch')
                        ON CONFLICT (tenant_id, book_id) DO UPDATE SET read_from = :from""")
                .param("from", Timestamp.from(from), Types.TIMESTAMP)
                .update();
    }

    @Override
    public void succeeded(Scope scope, Instant at) {
        // Before anything was read, the next read starts a day back again.
        statement(scope, """
                        INSERT INTO ticker_position (tenant_id, book_id, read_from, succeeded_at)
                        VALUES (:tenant, :book, :from, :succeeded)
                        ON CONFLICT (tenant_id, book_id) DO UPDATE SET succeeded_at = :succeeded""")
                .param("from", Timestamp.from(at.minus(java.time.Duration.ofDays(1))), Types.TIMESTAMP)
                .param("succeeded", Timestamp.from(at), Types.TIMESTAMP)
                .update();
    }

    private JdbcClient.StatementSpec statement(Scope scope, String sql) {
        return jdbc.sql(sql).param("tenant", scope.tenantId()).param("book", scope.bookId());
    }
}
