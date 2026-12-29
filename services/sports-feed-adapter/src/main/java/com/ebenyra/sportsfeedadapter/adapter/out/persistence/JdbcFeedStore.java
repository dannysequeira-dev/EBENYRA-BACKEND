package com.ebenyra.sportsfeedadapter.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.sportsfeedadapter.application.port.FeedStore;
import com.ebenyra.sportsfeedadapter.domain.FeedMapping;
import com.ebenyra.sportsfeedadapter.domain.Proposal;
import com.ebenyra.sportsfeedadapter.domain.Receipt;
import com.ebenyra.sportsfeedadapter.domain.StreamState;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class JdbcFeedStore implements FeedStore {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcFeedStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public StreamState lock(Scope scope, String providerId, String streamId) {
        statement(scope, providerId, streamId, """
                        INSERT INTO feed_stream (tenant_id, book_id, provider_id, stream_id)
                        VALUES (:tenant, :book, :provider, :stream)
                        ON CONFLICT DO NOTHING""").update();
        return select(scope, providerId, streamId, " FOR UPDATE").orElseThrow();
    }

    @Override
    public Optional<StreamState> stream(Scope scope, String providerId, String streamId) {
        return select(scope, providerId, streamId, "");
    }

    private Optional<StreamState> select(Scope scope, String providerId, String streamId, String lock) {
        return statement(scope, providerId, streamId, """
                        SELECT last_sequence, cursor, gap_through, revision FROM feed_stream
                        WHERE tenant_id = :tenant AND book_id = :book AND provider_id = :provider
                            AND stream_id = :stream""" + lock)
                .query((row, n) -> new StreamState(
                        row.getLong("last_sequence"),
                        row.getString("cursor"),
                        row.getLong("gap_through"),
                        row.getLong("revision")))
                .optional();
    }

    @Override
    public void save(Scope scope, String providerId, String streamId, StreamState state) {
        statement(scope, providerId, streamId, """
                        UPDATE feed_stream SET last_sequence = :sequence, cursor = :cursor, gap_through = :gapThrough,
                            revision = :revision
                        WHERE tenant_id = :tenant AND book_id = :book AND provider_id = :provider
                            AND stream_id = :stream""")
                .param("sequence", state.lastSequence())
                .param("cursor", state.cursor(), java.sql.Types.VARCHAR)
                .param("gapThrough", state.gapThrough())
                .param("revision", state.revision())
                .update();
    }

    private JdbcClient.StatementSpec statement(Scope scope, String providerId, String streamId, String sql) {
        return jdbc.sql(sql)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("provider", providerId)
                .param("stream", streamId);
    }

    @Override
    public Optional<Receipt> byMessage(Scope scope, String providerId, String streamId, String messageId) {
        return statement(scope, providerId, streamId, """
                        SELECT content FROM feed_receipt
                        WHERE tenant_id = :tenant AND book_id = :book AND provider_id = :provider
                            AND stream_id = :stream AND message_id = :message""")
                .param("message", messageId)
                .query((row, n) -> receipt(row.getString("content")))
                .optional();
    }

    @Override
    public Optional<Receipt> byId(Scope scope, UUID receiptId) {
        return jdbc.sql("SELECT content FROM feed_receipt WHERE tenant_id = :tenant AND book_id = :book AND id = :id")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("id", receiptId)
                .query((row, n) -> receipt(row.getString("content")))
                .optional();
    }

    @Override
    public List<Receipt> current(Scope scope, UUID marketId, boolean followsLine, Instant now, int limit) {
        return jdbc.sql("""
                        SELECT r.content FROM feed_receipt r
                        JOIN feed_stream s USING (tenant_id, book_id, provider_id, stream_id)
                        WHERE r.tenant_id = :tenant AND r.book_id = :book AND r.market_id = :market
                            AND r.follows_line = :follows AND r.expires_at > :now AND s.gap_through <= s.last_sequence
                            AND NOT EXISTS (
                                SELECT 1 FROM feed_receipt later
                                WHERE later.tenant_id = r.tenant_id AND later.book_id = r.book_id
                                    AND later.provider_id = r.provider_id AND later.stream_id = r.stream_id
                                    AND later.external_event_id = r.external_event_id
                                    AND later.external_market_id = r.external_market_id
                                    AND later.sequence > r.sequence)
                            AND NOT EXISTS (
                                SELECT 1 FROM feed_mapping m
                                WHERE m.tenant_id = r.tenant_id AND m.book_id = r.book_id
                                    AND m.provider_id = r.provider_id AND m.stream_id = r.stream_id
                                    AND m.external_event_id = r.external_event_id
                                    AND m.external_market_id = r.external_market_id
                                    AND m.content ->> 'retired' = 'true'
                                    AND m.version > (r.content ->> 'mappingVersion')::integer)
                        ORDER BY r.received_at DESC LIMIT :limit""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("market", marketId)
                .param("follows", followsLine)
                .param("now", Timestamp.from(now))
                .param("limit", limit)
                .query((row, n) -> receipt(row.getString("content")))
                .list();
    }

    @Override
    public Optional<Instant> lastAccepted(Scope scope, String providerId, String streamId) {
        return statement(scope, providerId, streamId, """
                        SELECT received_at FROM feed_receipt
                        WHERE tenant_id = :tenant AND book_id = :book AND provider_id = :provider
                            AND stream_id = :stream
                        ORDER BY sequence DESC LIMIT 1""")
                .query((row, n) -> row.getTimestamp("received_at").toInstant())
                .optional();
    }

    @Override
    public Set<String> mappedMarkets(Scope scope, String providerId, String streamId) {
        return Set.copyOf(
                statement(scope, providerId, streamId, """
                        SELECT key FROM (
                            SELECT DISTINCT ON (external_event_id, external_market_id)
                                external_event_id || ' ' || external_market_id AS key, content FROM feed_mapping
                            WHERE tenant_id = :tenant AND book_id = :book AND provider_id = :provider
                                AND stream_id = :stream
                            ORDER BY external_event_id, external_market_id, version DESC) latest
                        WHERE content ->> 'retired' IS DISTINCT FROM 'true'""").query(String.class).list());
    }

    @Override
    public void insert(Scope scope, Receipt receipt, boolean followsLine) {
        Proposal proposal = receipt.proposal();
        statement(scope, proposal.providerId(), proposal.streamId(), """
                        INSERT INTO feed_receipt (id, tenant_id, book_id, provider_id, stream_id, message_id, sequence,
                            external_event_id, external_market_id, market_id, received_at, expires_at, content, follows_line)
                        VALUES (:id, :tenant, :book, :provider, :stream, :message, :sequence, :event, :external,
                            :market, :received, :expires, CAST(:content AS json), :follows)""")
                .param("id", receipt.id())
                .param("message", proposal.messageId())
                .param("sequence", proposal.sequence())
                .param("event", proposal.externalEventId())
                .param("external", proposal.externalMarketId())
                .param("market", receipt.marketId())
                .param("received", Timestamp.from(receipt.receivedAt()))
                .param("expires", Timestamp.from(proposal.expiresAt()))
                .param("content", json.writeValueAsString(receipt))
                .param("follows", followsLine)
                .update();
    }

    @Override
    public int acceptedSince(Scope scope, String providerId, Instant since) {
        return jdbc.sql("""
                        SELECT count(*) FROM feed_receipt
                        WHERE tenant_id = :tenant AND book_id = :book AND provider_id = :provider
                            AND received_at > :since""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("provider", providerId)
                .param("since", Timestamp.from(since))
                .query(Integer.class)
                .single();
    }

    @Override
    public void refused(
            Scope scope, String providerId, String streamId, String messageId, String hash, String code, int limit) {
        statement(scope, providerId, streamId, """
                        INSERT INTO feed_refusal (tenant_id, book_id, provider_id, stream_id, message_id, payload_hash,
                            code)
                        SELECT :tenant, :book, :provider, :stream, :message, :hash, :code
                        WHERE (SELECT count(*) FROM feed_refusal
                            WHERE tenant_id = :tenant AND book_id = :book AND provider_id = :provider
                                AND recorded_at > now() - interval '1 minute') < :limit
                        ON CONFLICT DO NOTHING""")
                .param("message", messageId)
                .param("hash", hash)
                .param("code", code)
                .param("limit", limit)
                .update();
    }

    @Override
    public Optional<FeedMapping> mapping(
            Scope scope, String providerId, String streamId, String externalEventId, String externalMarketId) {
        return statement(scope, providerId, streamId, """
                        SELECT content FROM feed_mapping
                        WHERE tenant_id = :tenant AND book_id = :book AND provider_id = :provider
                            AND stream_id = :stream AND external_event_id = :event
                            AND external_market_id = :market
                        ORDER BY version DESC LIMIT 1""")
                .param("event", externalEventId)
                .param("market", externalMarketId)
                .query((row, n) -> json.readValue(row.getString("content"), FeedMapping.class))
                .optional();
    }

    @Override
    public boolean insert(Scope scope, FeedMapping mapping, String actor, String reason) {
        return statement(scope, mapping.providerId(), mapping.streamId(), """
                        INSERT INTO feed_mapping (tenant_id, book_id, provider_id, stream_id, external_event_id,
                            external_market_id, version, content, actor, reason)
                        VALUES (:tenant, :book, :provider, :stream, :event, :market, :version,
                            CAST(:content AS json), :actor, :reason)
                        ON CONFLICT DO NOTHING""")
                        .param("event", mapping.externalEventId())
                        .param("market", mapping.externalMarketId())
                        .param("version", mapping.version())
                        .param("content", json.writeValueAsString(mapping))
                        .param("actor", actor)
                        .param("reason", reason)
                        .update()
                == 1;
    }

    private Receipt receipt(String content) {
        return json.readValue(content, Receipt.class);
    }
}
