package com.ebenyra.experiencequery.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import com.ebenyra.experiencequery.domain.BoardRow;
import com.ebenyra.experiencequery.domain.Calculation;
import com.ebenyra.experiencequery.domain.EventCard;
import com.ebenyra.experiencequery.domain.ListedEvent;
import com.ebenyra.experiencequery.domain.MainLine;
import com.ebenyra.experiencequery.domain.MarketType;
import com.ebenyra.experiencequery.domain.OfferRow;
import com.ebenyra.experiencequery.domain.Offering;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

    private static final Logger LOG = LoggerFactory.getLogger(JdbcProjectionStore.class);

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final JdbcStreamStore log;

    JdbcProjectionStore(JdbcClient jdbc, JsonMapper json, JdbcStreamStore log) {
        this.log = log;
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
        log.restart(Instant.now());
        return generation;
    }

    @Override
    public void block() {
        jdbc.sql("UPDATE projection_state SET generation = generation + 1, phase = 'BLOCKED'")
                .update();
        log.restart(Instant.now());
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
        jdbc.sql("DELETE FROM main_line").update();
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
        boolean before = wasShown(scope, row.eventId());
        int changed = statement(scope, row.eventId(), """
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
        if (changed > 0) {
            log.append(scope, row.eventId(), before);
        }
    }

    @Override
    public void authority(Scope scope, UUID eventId, long boardRevision, Instant until) {
        boolean before = wasShown(scope, eventId);
        int changed = statement(scope, eventId, """
                        INSERT INTO board_authority (tenant_id, book_id, event_id, board_revision, authority_until)
                        VALUES (:tenant, :book, :event, :revision, :until)
                        ON CONFLICT (tenant_id, book_id, event_id) DO UPDATE SET board_revision = :revision,
                            authority_until = :until
                        WHERE (board_authority.board_revision, board_authority.authority_until)
                            < (:revision, :until)""")
                .param("revision", boardRevision)
                .param("until", time(until), Types.TIMESTAMP)
                .update();
        if (changed > 0) {
            log.append(scope, eventId, before);
        }
    }

    @Override
    public boolean offer(Scope scope, OfferRow row) {
        boolean before = wasShown(scope, row.eventId());
        int changed = statement(scope, row.eventId(), """
                        INSERT INTO offer (tenant_id, book_id, profile_id, market_id, event_id, revision, state,
                            board_revision, generation_id, price_version, market_revision, valid_until, selections, line, main_market_id,
                            sport_id, template_id, template_revision, period_code, cause)
                        VALUES (:tenant, :book, :profile, :market, :event, :revision, :state, :boardRevision,
                            :generation, :priceVersion, :marketRevision, :until, CAST(:selections AS json), :line, :main,
                            :sport, :template, :templateRevision, :period, :cause)
                        ON CONFLICT (tenant_id, book_id, profile_id, market_id) DO UPDATE SET revision = :revision,
                            state = :state, board_revision = :boardRevision, generation_id = :generation,
                            price_version = :priceVersion, market_revision = :marketRevision, valid_until = :until,
                            selections = CAST(:selections AS json), line = :line, main_market_id = :main,
                            sport_id = :sport, template_id = :template, template_revision = :templateRevision,
                            period_code = :period, cause = :cause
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
                .param("line", row.line())
                .param("main", row.mainMarketId())
                .param("sport", row.type() == null ? null : row.type().sportId(), Types.OTHER)
                .param("template", row.type() == null ? null : row.type().templateId(), Types.OTHER)
                .param(
                        "templateRevision",
                        row.type() == null ? null : row.type().templateRevision(),
                        Types.INTEGER)
                .param("period", row.type() == null ? null : row.type().periodCode(), Types.VARCHAR)
                .param("cause", row.cause(), Types.VARCHAR)
                .update();
        if (changed > 0) {
            log.append(scope, row.eventId(), before);
        }
        return changed > 0;
    }

    @Override
    public void mainLine(Scope scope, MainLine line) {
        boolean before = wasShown(scope, line.eventId());
        int changed = statement(scope, line.eventId(), """
                        INSERT INTO main_line AS held (tenant_id, book_id, profile_id, event_id, family_id,
                            main_market_id, pointer_revision, members, revision)
                        VALUES (:tenant, :book, :profile, :event, :family, :market, :pointer, CAST(:members AS json),
                            :revision)
                        ON CONFLICT (tenant_id, book_id, profile_id, event_id, family_id) DO UPDATE SET
                            main_market_id = :market, pointer_revision = :pointer, members = CAST(:members AS json),
                            revision = :revision
                        WHERE held.revision < :revision""")
                .param("profile", line.profileId())
                .param("family", line.familyId())
                .param("market", line.marketId())
                .param("pointer", line.pointerRevision())
                .param("members", json.writeValueAsString(line.marketIds()))
                .param("revision", line.revision())
                .update();
        if (changed > 0) {
            log.append(scope, line.eventId(), before);
        }
    }

    @Override
    public List<MainLine> mainLines(Scope scope, List<UUID> eventIds, UUID profileId) {
        if (eventIds.isEmpty() || profileId == null) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT event_id, family_id, main_market_id, pointer_revision, members, revision
                        FROM main_line
                        WHERE tenant_id = :tenant AND book_id = :book AND event_id IN (:events)
                            AND profile_id = :profile""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("events", eventIds)
                .param("profile", profileId)
                .query((row, n) -> new MainLine(
                        row.getObject("event_id", UUID.class),
                        profileId,
                        row.getString("family_id"),
                        row.getObject("main_market_id", UUID.class),
                        row.getLong("pointer_revision"),
                        List.of(json.readValue(row.getString("members"), UUID[].class)),
                        row.getLong("revision")))
                .list();
    }

    @Override
    public void distrust(Scope scope, UUID eventId) {
        boolean before = wasShown(scope, eventId);
        int changed = statement(scope, eventId, """
                        INSERT INTO distrusted_event (tenant_id, book_id, event_id) VALUES (:tenant, :book, :event)
                        ON CONFLICT DO NOTHING""").update();
        if (changed > 0) {
            log.append(scope, eventId, before);
        }
    }

    @Override
    public Optional<BoardRow> find(Scope scope, UUID eventId) {
        return statement(scope, eventId, BOARDS + " AND b.event_id = :event")
                .query((row, n) -> board(row))
                .optional();
    }

    @Override
    public List<ListedEvent> visible(
            Scope scope, List<String> statuses, Instant now, Filter filter, Position after, int limit) {
        return listed(scope, statuses, now, filter, after, null, limit);
    }

    @Override
    public Optional<ListedEvent> shown(Scope scope, UUID eventId, List<String> statuses, Instant now) {
        return shown(scope, List.of(eventId), statuses, now).stream().findFirst();
    }

    @Override
    public List<ListedEvent> shown(Scope scope, List<UUID> eventIds, List<String> statuses, Instant now) {
        if (eventIds.isEmpty()) {
            return List.of();
        }
        return listed(scope, statuses, now, new Filter(null, null, null, null, null), null, eventIds, eventIds.size());
    }

    private List<ListedEvent> listed(
            Scope scope,
            List<String> statuses,
            Instant now,
            Filter filter,
            Position after,
            List<UUID> only,
            int limit) {
        record Found(BoardRow board, EventCard card) {}
        List<Found> found = jdbc.sql("SELECT shown.*, c.sport_id, c.sport_revision, c.competition_id,"
                        + " c.competition_revision, c.season_id, c.season_revision, c.scheduled_start, c.participants"
                        + " FROM (" + BOARDS + """
                        ) shown JOIN event_card c ON c.tenant_id = :tenant AND c.book_id = :book
                            AND c.event_id = shown.event_id AND c.revision = shown.owner_revision
                        WHERE shown.intent = 'ON_BOARD' AND shown.sporting_status IN (:statuses)
                            AND shown.until > :now
                            AND (CAST(:every AS boolean) OR shown.event_id IN (:only))
                            AND (CAST(:sport AS uuid) IS NULL OR c.sport_id = :sport)
                            AND (CAST(:competition AS uuid) IS NULL OR c.competition_id = :competition)
                            AND (CAST(:season AS uuid) IS NULL OR c.season_id = :season)
                            AND (CAST(:from AS timestamptz) IS NULL OR c.scheduled_start >= :from)
                            AND (CAST(:to AS timestamptz) IS NULL OR c.scheduled_start < :to)
                            AND (CAST(:afterEvent AS uuid) IS NULL
                                OR (coalesce(c.scheduled_start, 'infinity'), shown.event_id)
                                    > (coalesce(CAST(:afterStart AS timestamptz), 'infinity'), :afterEvent))
                        ORDER BY coalesce(c.scheduled_start, 'infinity'), shown.event_id LIMIT :limit""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("statuses", statuses)
                .param("now", time(now))
                .param("every", only == null)
                .param("only", only == null ? List.of(new UUID(0, 0)) : only)
                .param("sport", filter.sportId(), Types.OTHER)
                .param("competition", filter.competitionId(), Types.OTHER)
                .param("season", filter.seasonId(), Types.OTHER)
                .param("from", filter.startFrom() == null ? null : time(filter.startFrom()), Types.TIMESTAMP)
                .param("to", filter.startTo() == null ? null : time(filter.startTo()), Types.TIMESTAMP)
                .param("afterEvent", after == null ? null : after.eventId(), Types.OTHER)
                .param(
                        "afterStart",
                        after == null || after.scheduledStart() == null ? null : time(after.scheduledStart()),
                        Types.TIMESTAMP)
                .param("limit", limit)
                .query((row, n) -> new Found(board(row), card(row)))
                .list();
        Map<EventCard.Ref, String> names = names(
                scope,
                found.stream()
                        .flatMap(one -> one.card().names().stream())
                        .map(EventCard.Named::ref)
                        .distinct()
                        .toList());
        // Every name is there: a card is only kept with all of its names, and both are cleared together.
        return found.stream()
                .map(one -> new ListedEvent(
                        one.board(),
                        one.card(),
                        one.card().names().stream()
                                .map(EventCard.Named::ref)
                                .distinct()
                                .collect(Collectors.toMap(ref -> ref, names::get))))
                .toList();
    }

    /** One read for a whole page. */
    private Map<EventCard.Ref, String> names(Scope scope, List<EventCard.Ref> refs) {
        if (refs.isEmpty()) {
            return Map.of();
        }
        Map<EventCard.Ref, String> names = new HashMap<>();
        jdbc.sql("""
                        SELECT entry_id, revision, name FROM catalog_name
                        WHERE tenant_id = :tenant AND entry_id IN (:ids)""")
                .param("tenant", scope.tenantId())
                .param("ids", refs.stream().map(EventCard.Ref::id).toList())
                .query((row, n) -> Map.entry(
                        new EventCard.Ref(row.getObject("entry_id", UUID.class), row.getInt("revision")),
                        row.getString("name")))
                .list()
                .forEach(entry -> names.put(entry.getKey(), entry.getValue()));
        return names;
    }

    private EventCard card(ResultSet row) throws SQLException {
        Timestamp start = row.getTimestamp("scheduled_start");
        return new EventCard(
                row.getObject("event_id", UUID.class),
                row.getInt("owner_revision"),
                ref(row, "sport"),
                ref(row, "competition"),
                ref(row, "season"),
                start == null ? null : start.toInstant(),
                json.readValue(row.getString("participants"), new TypeReference<List<EventCard.Participant>>() {}));
    }

    private static EventCard.Ref ref(ResultSet row, String kind) throws SQLException {
        UUID id = row.getObject(kind + "_id", UUID.class);
        return id == null ? null : new EventCard.Ref(id, row.getInt(kind + "_revision"));
    }

    @Override
    public Offering offering(Scope scope, List<String> statuses, Instant now) {
        // At most this many combinations; a book with more seasons on offer at once is beyond this view.
        List<Offering.Group> groups = jdbc.sql("SELECT c.sport_id, c.sport_revision, c.competition_id,"
                        + " c.competition_revision, c.season_id, c.season_revision,"
                        + " count(*) FILTER (WHERE shown.sporting_status = 'IN_PROGRESS') AS live"
                        + " FROM (" + BOARDS + """
                        ) shown JOIN event_card c ON c.tenant_id = :tenant AND c.book_id = :book
                            AND c.event_id = shown.event_id AND c.revision = shown.owner_revision
                        WHERE shown.intent = 'ON_BOARD' AND shown.sporting_status IN (:statuses)
                            AND shown.until > :now
                        GROUP BY c.sport_id, c.sport_revision, c.competition_id, c.competition_revision,
                            c.season_id, c.season_revision
                        ORDER BY c.sport_id, c.competition_id, c.season_id, c.sport_revision,
                            c.competition_revision, c.season_revision
                        LIMIT 1001""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("statuses", statuses)
                .param("now", time(now))
                .query((row, n) -> new Offering.Group(
                        ref(row, "sport"), ref(row, "competition"), ref(row, "season"), row.getInt("live")))
                .list();
        if (groups.size() > 1000) {
            // Said aloud: what is cut off is missing from navigation, though the event lists still show it.
            LOG.warn("The navigation of a book is cut off at 1000 combinations of sport, competition and season");
            groups = groups.subList(0, 1000);
        }
        var offered = groups;
        return new Offering(
                offered,
                names(
                        scope,
                        offered.stream()
                                .flatMap(group -> Stream.of(group.sport(), group.competition(), group.season()))
                                .filter(Objects::nonNull)
                                .distinct()
                                .toList()));
    }

    @Override
    public long generation() {
        return jdbc.sql("SELECT generation FROM projection_state")
                .query(Long.class)
                .single();
    }

    private static final String OFFERS = """
            SELECT event_id, profile_id, market_id, revision, state, board_revision, generation_id,
                price_version, market_revision, valid_until, selections, line, main_market_id,
                sport_id, template_id, template_revision, period_code, cause
            FROM offer WHERE tenant_id = :tenant AND book_id = :book
            """;

    @Override
    public List<OfferRow> offers(Scope scope, UUID eventId) {
        return statement(scope, eventId, OFFERS + " AND event_id = :event ORDER BY profile_id, market_id")
                .query((row, n) -> offer(row))
                .list();
    }

    @Override
    public List<OfferRow> offers(Scope scope, List<UUID> eventIds, UUID profileId, Set<UUID> templateIds) {
        if (eventIds.isEmpty() || profileId == null || templateIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql(OFFERS
                        + " AND event_id IN (:events) AND profile_id = :profile AND template_id IN (:templates)"
                        + " AND main_market_id IS NULL")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("events", eventIds)
                .param("profile", profileId)
                .param("templates", templateIds)
                .query((row, n) -> offer(row))
                .list();
    }

    @Override
    public List<Calculation> calculations(Scope scope, List<UUID> eventIds, UUID profileId) {
        if (eventIds.isEmpty() || profileId == null) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT event_id, state, board_revision, generation_id, max(valid_until) AS until
                        FROM offer
                        WHERE tenant_id = :tenant AND book_id = :book AND event_id IN (:events)
                            AND profile_id = :profile
                        GROUP BY event_id, state, board_revision, generation_id""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("events", eventIds)
                .param("profile", profileId)
                .query((row, n) -> new Calculation(
                        row.getObject("event_id", UUID.class),
                        row.getString("state"),
                        row.getLong("board_revision"),
                        row.getObject("generation_id", UUID.class),
                        row.getTimestamp("until").toInstant()))
                .list();
    }

    @Override
    public Optional<OfferRow> offer(Scope scope, UUID profileId, UUID marketId) {
        return jdbc.sql(OFFERS + " AND profile_id = :profile AND market_id = :market")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", profileId)
                .param("market", marketId)
                .query((row, n) -> offer(row))
                .optional();
    }

    private OfferRow offer(ResultSet row) throws SQLException {
        return new OfferRow(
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
                json.readValue(row.getString("selections"), new TypeReference<List<OfferRow.Selection>>() {}),
                row.getString("line"),
                row.getObject("main_market_id", UUID.class),
                row.getObject("sport_id", UUID.class) == null
                        ? null
                        : new MarketType(
                                row.getObject("sport_id", UUID.class),
                                row.getObject("template_id", UUID.class),
                                row.getInt("template_revision"),
                                row.getString("period_code")),
                row.getString("cause"));
    }

    /**
     * Whether a client may hold the event from before this change: it could be seen at some time since the last sweep.
     * The log stays locked, so nothing makes it visible unnoticed between this and the change.
     */
    private boolean wasShown(Scope scope, UUID eventId) {
        return shown(scope, eventId, List.of("SCHEDULED", "IN_PROGRESS"), log.lock(scope))
                .isPresent();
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
