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
    public boolean take(Scope scope, UUID instructionId, String state) {
        return statement(scope, """
                        INSERT INTO ticker_taken (tenant_id, book_id, instruction_id, state)
                        VALUES (:tenant, :book, :instruction, :state) ON CONFLICT DO NOTHING""")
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
    public Optional<Instant> readFrom(Scope scope) {
        return statement(scope, """
                        SELECT read_from FROM ticker_position WHERE tenant_id = :tenant AND book_id = :book""")
                .query((row, n) -> row.getTimestamp("read_from").toInstant())
                .optional();
    }

    @Override
    public void readUpTo(Scope scope, Instant from, Instant succeededAt) {
        statement(scope, """
                        INSERT INTO ticker_position (tenant_id, book_id, read_from, succeeded_at)
                        VALUES (:tenant, :book, :from, :succeeded)
                        ON CONFLICT (tenant_id, book_id)
                            DO UPDATE SET read_from = :from, succeeded_at = :succeeded""")
                .param("from", Timestamp.from(from), Types.TIMESTAMP)
                .param("succeeded", Timestamp.from(succeededAt), Types.TIMESTAMP)
                .update();
    }

    private JdbcClient.StatementSpec statement(Scope scope, String sql) {
        return jdbc.sql(sql).param("tenant", scope.tenantId()).param("book", scope.bookId());
    }
}
