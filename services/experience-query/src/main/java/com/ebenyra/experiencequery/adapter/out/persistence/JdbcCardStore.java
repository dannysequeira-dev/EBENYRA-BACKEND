package com.ebenyra.experiencequery.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.CardStore;
import com.ebenyra.experiencequery.domain.EventCard;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class JdbcCardStore implements CardStore {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final JdbcStreamStore log;

    JdbcCardStore(JdbcClient jdbc, JsonMapper json, JdbcStreamStore log) {
        this.log = log;
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public List<Missing> missing(Scope scope, UUID after, int limit) {
        return jdbc.sql("""
                        SELECT b.event_id, b.owner_revision FROM board b
                        WHERE b.tenant_id = :tenant AND b.book_id = :book AND b.intent = 'ON_BOARD'
                            AND b.event_id > :after AND NOT EXISTS (SELECT 1 FROM event_card c
                                WHERE c.tenant_id = b.tenant_id AND c.book_id = b.book_id
                                    AND c.event_id = b.event_id AND c.revision = b.owner_revision)
                        ORDER BY b.event_id LIMIT :limit""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("after", after)
                .param("limit", limit)
                .query((row, n) -> new Missing(row.getObject("event_id", UUID.class), row.getInt("owner_revision")))
                .list();
    }

    @Override
    public boolean named(Scope scope, EventCard.Named named) {
        return jdbc.sql("""
                        SELECT count(*) FROM catalog_name
                        WHERE tenant_id = :tenant AND entry_id = :id AND revision = :revision""")
                        .param("tenant", scope.tenantId())
                        .param("id", named.ref().id())
                        .param("revision", named.ref().revision())
                        .query(Integer.class)
                        .single()
                > 0;
    }

    @Override
    public boolean keep(Scope scope, EventCard card, Map<EventCard.Named, String> names) {
        // Held until the end of the transaction, so that a rebuild cannot clear between the check and the card.
        jdbc.sql("SELECT generation FROM projection_state FOR SHARE")
                .query(Long.class)
                .single();
        names.forEach((named, name) -> jdbc.sql("""
                        INSERT INTO catalog_name (tenant_id, entry_id, revision, kind, name)
                        VALUES (:tenant, :id, :revision, :kind, :name) ON CONFLICT DO NOTHING""")
                .param("tenant", scope.tenantId())
                .param("id", named.ref().id())
                .param("revision", named.ref().revision())
                .param("kind", named.kind().name())
                .param("name", name)
                .update());
        if (!card.names().stream().allMatch(named -> named(scope, named))) {
            return false;
        }
        // Locked before the card can make the event visible, so that no change is judged in between.
        log.lock(scope);
        int kept = jdbc.sql("""
                        INSERT INTO event_card (tenant_id, book_id, event_id, revision, sport_id, sport_revision,
                            competition_id, competition_revision, season_id, season_revision, scheduled_start,
                            participants)
                        VALUES (:tenant, :book, :event, :revision, :sport, :sportRevision, :competition,
                            :competitionRevision, :season, :seasonRevision, :start, CAST(:participants AS json))
                        ON CONFLICT (tenant_id, book_id, event_id) DO UPDATE SET revision = :revision,
                            sport_id = :sport, sport_revision = :sportRevision, competition_id = :competition,
                            competition_revision = :competitionRevision, season_id = :season,
                            season_revision = :seasonRevision, scheduled_start = :start,
                            participants = CAST(:participants AS json)
                        WHERE event_card.revision < :revision""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("event", card.eventId())
                .param("revision", card.revision())
                .param("sport", card.sport().id())
                .param("sportRevision", card.sport().revision())
                .param("competition", id(card.competition()), Types.OTHER)
                .param("competitionRevision", revision(card.competition()), Types.INTEGER)
                .param("season", id(card.season()), Types.OTHER)
                .param("seasonRevision", revision(card.season()), Types.INTEGER)
                .param(
                        "start",
                        card.scheduledStart() == null
                                ? null
                                : OffsetDateTime.ofInstant(card.scheduledStart(), ZoneOffset.UTC),
                        Types.TIMESTAMP_WITH_TIMEZONE)
                .param("participants", json.writeValueAsString(card.participants()))
                .update();
        if (kept > 0) {
            // Without the card of its revision the event was not shown.
            log.append(scope, card.eventId(), false);
        }
        return kept > 0;
    }

    @Override
    public int countMissing(Scope scope) {
        return jdbc.sql("""
                        SELECT count(*) FROM board b
                        WHERE b.tenant_id = :tenant AND b.book_id = :book AND b.intent = 'ON_BOARD'
                            AND NOT EXISTS (SELECT 1 FROM event_card c
                                WHERE c.tenant_id = b.tenant_id AND c.book_id = b.book_id
                                    AND c.event_id = b.event_id AND c.revision = b.owner_revision)""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query(Integer.class)
                .single();
    }

    @Override
    public void clear() {
        jdbc.sql("DELETE FROM event_card").update();
        jdbc.sql("DELETE FROM catalog_name").update();
    }

    private static UUID id(EventCard.Ref ref) {
        return ref == null ? null : ref.id();
    }

    private static Integer revision(EventCard.Ref ref) {
        return ref == null ? null : ref.revision();
    }
}
