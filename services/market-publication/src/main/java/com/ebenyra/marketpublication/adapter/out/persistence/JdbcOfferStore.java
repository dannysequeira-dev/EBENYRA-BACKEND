package com.ebenyra.marketpublication.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.OfferStore;
import com.ebenyra.marketpublication.domain.Attribution;
import com.ebenyra.marketpublication.domain.FamilyMainLine;
import com.ebenyra.marketpublication.domain.Invalidation;
import com.ebenyra.marketpublication.domain.Offer;
import com.ebenyra.marketpublication.domain.PricedMarket;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Snapshots are appended; the offer of a market is a pointer to one of them with its state. */
@Component
public class JdbcOfferStore implements OfferStore {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcOfferStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<Offer> find(Scope scope, UUID profileId, UUID marketId) {
        return statement(scope, profileId, """
                        SELECT state, cause, version, revision, board_revision, valid_until FROM market_offer
                        WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile
                            AND market_id = :market""")
                .param("market", marketId)
                .query((row, n) -> offer(row))
                .optional();
    }

    @Override
    public Optional<PricedMarket> published(Scope scope, UUID profileId, UUID marketId) {
        return statement(scope, profileId, """
                        SELECT p.content FROM market_offer o
                        JOIN publication p USING (tenant_id, book_id, profile_id, market_id, version)
                        WHERE o.tenant_id = :tenant AND o.book_id = :book AND o.profile_id = :profile
                            AND o.market_id = :market""")
                .param("market", marketId)
                .query((row, n) -> json.readValue(row.getString("content"), PricedMarket.class))
                .optional();
    }

    @Override
    public List<Published> ofEvents(Scope scope, List<UUID> eventIds) {
        return jdbc.sql("""
                        SELECT o.state, o.cause, o.version, o.revision, o.board_revision, o.valid_until, p.content
                        FROM market_offer o
                        JOIN publication p USING (tenant_id, book_id, profile_id, market_id, version)
                        WHERE o.tenant_id = :tenant AND o.book_id = :book AND p.event_id IN (:events)
                        ORDER BY p.event_id, o.profile_id, o.market_id""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("events", eventIds)
                .query((row, n) ->
                        new Published(offer(row), json.readValue(row.getString("content"), PricedMarket.class)))
                .list();
    }

    private static final String MAIN_LINES = """
            SELECT profile_id, event_id, family_id, main_market_id, pointer_revision, members, revision
            FROM main_line WHERE tenant_id = :tenant AND book_id = :book
            """;

    @Override
    public Optional<FamilyMainLine> mainLine(Scope scope, UUID profileId, UUID eventId, String familyId) {
        return statement(
                        scope,
                        profileId,
                        MAIN_LINES + " AND profile_id = :profile AND event_id = :event AND family_id = :family")
                .param("event", eventId)
                .param("family", familyId)
                .query((row, n) -> mainLine(row))
                .optional();
    }

    @Override
    public void saveMainLine(Scope scope, FamilyMainLine line) {
        statement(scope, line.profileId(), """
                        INSERT INTO main_line (tenant_id, book_id, profile_id, event_id, family_id, main_market_id,
                            pointer_revision, members, revision)
                        VALUES (:tenant, :book, :profile, :event, :family, :market, :pointer, CAST(:members AS json),
                            :revision)
                        ON CONFLICT (tenant_id, book_id, profile_id, event_id, family_id) DO UPDATE SET
                            main_market_id = :market, pointer_revision = :pointer, members = CAST(:members AS json),
                            revision = :revision""")
                .param("event", line.eventId())
                .param("family", line.familyId())
                .param("market", line.marketId())
                .param("pointer", line.pointerRevision())
                .param("members", json.writeValueAsString(line.marketIds()))
                .param("revision", line.revision())
                .update();
    }

    @Override
    public List<FamilyMainLine> mainLines(Scope scope, List<UUID> eventIds) {
        return jdbc.sql(MAIN_LINES + " AND event_id IN (:events) ORDER BY event_id, profile_id, family_id")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("events", eventIds)
                .query((row, n) -> mainLine(row))
                .list();
    }

    private FamilyMainLine mainLine(ResultSet row) throws SQLException {
        return new FamilyMainLine(
                row.getObject("profile_id", UUID.class),
                row.getObject("event_id", UUID.class),
                row.getString("family_id"),
                row.getObject("main_market_id", UUID.class),
                row.getLong("pointer_revision"),
                List.of(json.readValue(row.getString("members"), UUID[].class)),
                row.getLong("revision"));
    }

    @Override
    public Map<UUID, Offer> open(Scope scope, UUID profileId, UUID eventId) {
        Map<UUID, Offer> open = new LinkedHashMap<>();
        statement(scope, profileId, """
                        SELECT o.market_id, o.state, o.cause, o.version, o.revision, o.board_revision, o.valid_until
                        FROM market_offer o
                        JOIN publication p USING (tenant_id, book_id, profile_id, market_id, version)
                        WHERE o.tenant_id = :tenant AND o.book_id = :book AND o.profile_id = :profile
                            AND o.state = 'OPEN' AND p.event_id = :event
                        ORDER BY o.market_id""")
                .param("event", eventId)
                .query((row, n) -> Map.entry(row.getObject("market_id", UUID.class), offer(row)))
                .list()
                .forEach(entry -> open.put(entry.getKey(), entry.getValue()));
        return open;
    }

    @Override
    public List<Lapsed> lapsed(Instant now, int limit) {
        return jdbc.sql("""
                        SELECT o.tenant_id, o.book_id, o.profile_id, o.market_id, p.event_id FROM market_offer o
                        JOIN publication p USING (tenant_id, book_id, profile_id, market_id, version)
                        JOIN event_board b ON b.tenant_id = o.tenant_id AND b.book_id = o.book_id
                            AND b.event_id = p.event_id
                        WHERE o.state = 'OPEN' AND (o.valid_until <= :now OR o.board_revision <> b.revision)
                        ORDER BY o.valid_until LIMIT :limit""")
                .param("now", Timestamp.from(now))
                .param("limit", limit)
                .query((row, n) -> new Lapsed(
                        new Scope(row.getObject("tenant_id", UUID.class), row.getObject("book_id", UUID.class)),
                        row.getObject("profile_id", UUID.class),
                        row.getObject("market_id", UUID.class),
                        row.getObject("event_id", UUID.class)))
                .list();
    }

    @Override
    public void publish(Scope scope, PricedMarket price, Offer offer, String actor, String reason) {
        statement(scope, price.profileId(), """
                        INSERT INTO publication (tenant_id, book_id, profile_id, market_id, version, event_id,
                            generation_id, board_revision, content, actor, reason)
                        VALUES (:tenant, :book, :profile, :market, :version, :event, :generation, :boardRevision,
                            CAST(:content AS json), :actor, :reason)""")
                .param("market", price.marketId())
                .param("version", price.version())
                .param("event", price.eventId())
                .param("generation", price.generationId())
                .param("boardRevision", offer.boardRevision())
                .param("content", json.writeValueAsString(price))
                .param("actor", actor)
                .param("reason", reason)
                .update();
        statement(scope, price.profileId(), """
                        INSERT INTO market_offer (tenant_id, book_id, profile_id, market_id, state, version,
                            revision, board_revision, valid_until, cause)
                        VALUES (:tenant, :book, :profile, :market, :state, :version, :revision, :boardRevision,
                            :until, :cause)
                        ON CONFLICT (tenant_id, book_id, profile_id, market_id)
                        DO UPDATE SET state = :state, cause = :cause, version = :version, revision = :revision,
                            board_revision = :boardRevision, valid_until = :until""")
                .param("market", price.marketId())
                .param("version", offer.version())
                .param("revision", offer.revision())
                .param("boardRevision", offer.boardRevision())
                .param("until", Timestamp.from(offer.validUntil()))
                .param("state", offer.state().name())
                .param("cause", offer.cause(), java.sql.Types.VARCHAR)
                .update();
        append(scope, price.profileId(), price.marketId(), offer, actor, reason, null);
    }

    @Override
    public void save(
            Scope scope, UUID profileId, UUID marketId, Offer offer, String actor, String reason, Attribution by) {
        statement(scope, profileId, """
                        UPDATE market_offer SET state = :state, cause = :cause, revision = :revision
                        WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile
                            AND market_id = :market""")
                .param("market", marketId)
                .param("state", offer.state().name())
                .param("revision", offer.revision())
                .param("cause", offer.cause(), java.sql.Types.VARCHAR)
                .update();
        append(scope, profileId, marketId, offer, actor, reason, by);
    }

    @Override
    public Live live(Scope scope, Instant now, Instant statedAfter) {
        return jdbc.sql("""
                        SELECT count(*) AS offers, max(o.valid_until) AS latest FROM market_offer o
                        JOIN publication p USING (tenant_id, book_id, profile_id, market_id, version)
                        JOIN event_board b ON b.tenant_id = o.tenant_id AND b.book_id = o.book_id
                            AND b.event_id = p.event_id
                        WHERE o.tenant_id = :tenant AND o.book_id = :book AND o.state = 'OPEN'
                            AND o.valid_until > :now AND o.board_revision = b.revision AND b.intent = 'ON_BOARD'
                            AND b.sporting_status IN ('SCHEDULED', 'IN_PROGRESS') AND b.observed_at > :stated""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("now", Timestamp.from(now))
                .param("stated", Timestamp.from(statedAfter))
                .query((row, n) -> new Live(
                        row.getLong("offers"),
                        row.getTimestamp("latest") == null
                                ? null
                                : row.getTimestamp("latest").toInstant()))
                .single();
    }

    private void append(
            Scope scope, UUID profileId, UUID marketId, Offer offer, String actor, String reason, Attribution by) {
        statement(scope, profileId, """
                        INSERT INTO offer_change (tenant_id, book_id, profile_id, market_id, revision, state, cause,
                            version, actor, reason, originator_kind, originator_ref, decision_id, grant_version)
                        VALUES (:tenant, :book, :profile, :market, :revision, :state, :cause, :version, :actor,
                            :reason, :kind, :originator, :decision, :grant)""")
                .param("market", marketId)
                .param("revision", offer.revision())
                .param("state", offer.state().name())
                .param("cause", offer.cause(), java.sql.Types.VARCHAR)
                .param("version", offer.version())
                .param("actor", actor)
                .param("reason", reason)
                .param("kind", by == null ? null : by.kind(), java.sql.Types.VARCHAR)
                .param("originator", by == null ? null : by.reference(), java.sql.Types.VARCHAR)
                .param("decision", by == null ? null : by.decisionId(), java.sql.Types.OTHER)
                .param("grant", by == null ? null : by.grantVersion(), java.sql.Types.BIGINT)
                .update();
    }

    private JdbcClient.StatementSpec statement(Scope scope, UUID profileId, String sql) {
        return jdbc.sql(sql)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", profileId);
    }

    private static Offer offer(ResultSet row) throws SQLException {
        return new Offer(
                Offer.State.valueOf(row.getString("state")),
                row.getString("cause"),
                row.getLong("version"),
                row.getLong("revision"),
                row.getLong("board_revision"),
                row.getTimestamp("valid_until").toInstant());
    }

    @Override
    public int marketStated(UUID tenantId, UUID marketId, int revision) {
        return jdbc.sql("""
                        INSERT INTO market_statement AS held (tenant_id, market_id, revision)
                        VALUES (:tenant, :market, :revision)
                        ON CONFLICT (tenant_id, market_id)
                        DO UPDATE SET revision = greatest(held.revision, :revision)
                        RETURNING revision""")
                .param("tenant", tenantId)
                .param("market", marketId)
                .param("revision", revision)
                .query(Integer.class)
                .single();
    }

    @Override
    public List<Lapsed> openOf(UUID tenantId, UUID marketId) {
        return open(jdbc.sql(OPEN + " AND o.tenant_id = :tenant AND o.market_id = :market" + OPEN_ORDER)
                .param("tenant", tenantId)
                .param("market", marketId));
    }

    @Override
    public List<Lapsed> openEverywhere() {
        return open(jdbc.sql(OPEN + OPEN_ORDER));
    }

    private static final String OPEN = """
            SELECT o.tenant_id, o.book_id, o.profile_id, o.market_id, p.event_id FROM market_offer o
            JOIN publication p USING (tenant_id, book_id, profile_id, market_id, version)
            WHERE o.state = 'OPEN'""";

    private static final String OPEN_ORDER = " ORDER BY p.event_id, o.book_id, o.profile_id, o.market_id";

    @Override
    public List<Lapsed> openIn(Scope scope) {
        return open(jdbc.sql(OPEN + " AND o.tenant_id = :tenant AND o.book_id = :book" + OPEN_ORDER)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId()));
    }

    private static List<Lapsed> open(JdbcClient.StatementSpec query) {
        return query.query((row, n) -> new Lapsed(
                        new Scope(row.getObject("tenant_id", UUID.class), row.getObject("book_id", UUID.class)),
                        row.getObject("profile_id", UUID.class),
                        row.getObject("market_id", UUID.class),
                        row.getObject("event_id", UUID.class)))
                .list();
    }

    @Override
    public PriceStatement priceStated(Scope scope, UUID profileId, UUID marketId, long version, boolean contradicted) {
        return jdbc.sql("""
                        INSERT INTO price_statement AS held (tenant_id, book_id, profile_id, market_id, version,
                            contradicted)
                        VALUES (:tenant, :book, :profile, :market, :version, :contradicted)
                        ON CONFLICT (tenant_id, book_id, profile_id, market_id)
                        DO UPDATE SET version = greatest(held.version, :version),
                            contradicted = held.contradicted OR :contradicted
                        RETURNING version, contradicted""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", profileId)
                .param("market", marketId)
                .param("version", version)
                .param("contradicted", contradicted)
                .query((row, n) -> new PriceStatement(row.getLong("version"), row.getBoolean("contradicted")))
                .single();
    }

    @Override
    public void lockInvalidations(Scope scope, boolean alone) {
        String lock = alone ? "pg_advisory_xact_lock" : "pg_advisory_xact_lock_shared";
        jdbc.sql("SELECT count(*) FROM (SELECT " + lock + "(hashtextextended(:scope, 14))) locked")
                .param("scope", "invalidation/" + scope.tenantId() + "/" + scope.bookId())
                .query(Long.class)
                .single();
    }

    @Override
    public void invalidated(Scope scope, Invalidation invalidation) {
        jdbc.sql("""
                        INSERT INTO invalidation (tenant_id, book_id, event_id, kind, model_id, model_version,
                            policy_version, effective_at)
                        VALUES (:tenant, :book, :event, :kind, :model, :version, :policy, :effective)
                        ON CONFLICT DO NOTHING""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("event", invalidation.eventId())
                .param("kind", invalidation.kind().name())
                .param("model", invalidation.modelId())
                .param("version", invalidation.modelVersion())
                .param("policy", invalidation.policyVersion())
                .param("effective", invalidation.effectiveAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    @Override
    public List<Invalidation> invalidations(Scope scope) {
        return jdbc.sql("""
                        SELECT event_id, kind, model_id, model_version, policy_version, effective_at
                        FROM invalidation WHERE tenant_id = :tenant AND book_id = :book""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query((row, n) -> new Invalidation(
                        row.getObject("event_id", UUID.class),
                        Invalidation.Kind.valueOf(row.getString("kind")),
                        row.getString("model_id"),
                        row.getObject("model_version", Integer.class),
                        row.getObject("policy_version", Long.class),
                        row.getObject("effective_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    @Override
    public void tradingStated(Scope scope, UUID profileId, UUID marketId, long version, boolean suspended) {
        jdbc.sql("""
                        INSERT INTO trading_suspension AS held (tenant_id, book_id, profile_id, market_id, version,
                            suspended)
                        VALUES (:tenant, :book, :profile, :market, :version, :suspended)
                        ON CONFLICT (tenant_id, book_id, profile_id, market_id)
                        DO UPDATE SET version = :version, suspended = :suspended
                        WHERE held.version < :version OR held.version = :version AND :suspended""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", profileId)
                .param("market", marketId)
                .param("version", version)
                .param("suspended", suspended)
                .update();
    }

    @Override
    public boolean tradingSuspended(Scope scope, UUID profileId, UUID marketId) {
        return jdbc.sql("""
                        SELECT count(*) FROM trading_suspension
                        WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile
                            AND market_id = :market AND suspended""")
                        .param("tenant", scope.tenantId())
                        .param("book", scope.bookId())
                        .param("profile", profileId)
                        .param("market", marketId)
                        .query(Long.class)
                        .single()
                > 0;
    }
}
