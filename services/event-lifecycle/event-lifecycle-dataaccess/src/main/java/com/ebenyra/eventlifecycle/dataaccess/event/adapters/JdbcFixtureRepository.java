package com.ebenyra.eventlifecycle.dataaccess.event.adapters;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.eventlifecycle.dataaccess.event.entities.FixtureDocument;
import com.ebenyra.eventlifecycle.dataaccess.event.mappers.FixtureDocumentMapper;
import com.ebenyra.eventlifecycle.domain.core.entities.Fixture;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.Change;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.EventStatus;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.RelationType;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.Relationship;
import com.ebenyra.eventlifecycle.domain.service.ports.dataaccess.FixtureRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * The current row of a fixture carries what lists filter and sort by; the document of its revision carries the
 * whole fixture. Both are written by the same statement list, in the transaction of the caller.
 */
public final class JdbcFixtureRepository implements FixtureRepository {

    private static final String CURRENT = """
            SELECT r.document FROM event e
            JOIN event_revision r ON r.event_id = e.id AND r.revision = e.revision
            WHERE e.tenant_id = :tenant""";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcFixtureRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void create(Fixture fixture, Change change) {
        int added = jdbc.sql("""
                        INSERT INTO event (id, tenant_id, fixture_key, sport_id, competition_id, season_id, status,
                            scheduled_start, revision, status_changed_at, source)
                        VALUES (:id, :tenant, :key, :sport, :competition, :season, :status, :start, :revision,
                            :changedAt, 'MANUAL')
                        ON CONFLICT (tenant_id, fixture_key) DO NOTHING""")
                .param("id", fixture.id())
                .param("tenant", fixture.tenantId())
                .param("key", fixture.fixtureKey())
                .param("sport", fixture.sport().id())
                .param("competition", fixture.competition().id())
                .param("season", fixture.season().id())
                .param("status", fixture.status().name())
                .param("start", Timestamp.from(fixture.scheduledStart()))
                .param("revision", fixture.revision())
                .param("changedAt", Timestamp.from(fixture.statusChangedAt()))
                .update();
        if (added == 0) {
            throw Problem.conflict("FIXTURE_KEY_EXISTS", "Another fixture has this key");
        }
        append(fixture, change);
    }

    @Override
    public void save(Fixture fixture, Change change) {
        int saved = jdbc.sql("""
                        UPDATE event SET status = :status, scheduled_start = :start, revision = :revision,
                            status_changed_at = :changedAt
                        WHERE tenant_id = :tenant AND id = :id AND revision = :revision - 1""")
                .param("status", fixture.status().name())
                .param("start", Timestamp.from(fixture.scheduledStart()))
                .param("revision", fixture.revision())
                .param("changedAt", Timestamp.from(fixture.statusChangedAt()))
                .param("tenant", fixture.tenantId())
                .param("id", fixture.id())
                .update();
        if (saved != 1) {
            throw Problem.conflict("STALE_REVISION", "The event has another current revision");
        }
        append(fixture, change);
    }

    private void append(Fixture fixture, Change change) {
        jdbc.sql("""
                        INSERT INTO event_revision (event_id, revision, facts, previous_status,
                            previous_scheduled_start, actor, reason, recorded_at, document)
                        VALUES (:id, :revision, :facts, :previousStatus, :previousStart, :actor, :reason, :at,
                            CAST(:document AS jsonb))""")
                .param("id", fixture.id())
                .param("revision", fixture.revision())
                .param("facts", String.join(",", change.facts()))
                .param(
                        "previousStatus",
                        change.previousStatus() == null
                                ? null
                                : change.previousStatus().name(),
                        java.sql.Types.VARCHAR)
                .param(
                        "previousStart",
                        change.previousScheduledStart() == null
                                ? null
                                : Timestamp.from(change.previousScheduledStart()),
                        java.sql.Types.TIMESTAMP)
                .param("actor", change.actor())
                .param("reason", change.reason())
                .param("at", Timestamp.from(change.at()))
                .param("document", json.writeValueAsString(FixtureDocumentMapper.document(fixture)))
                .update();
    }

    @Override
    public Optional<Fixture> lock(UUID tenantId, UUID id) {
        // The row lock first; the document is then read for the revision that the locked row states.
        Optional<Integer> revision = jdbc.sql(
                        "SELECT revision FROM event WHERE tenant_id = :tenant AND id = :id FOR UPDATE")
                .param("tenant", tenantId)
                .param("id", id)
                .query(Integer.class)
                .optional();
        return revision.flatMap(current -> findRevision(tenantId, id, current));
    }

    @Override
    public Optional<Fixture> find(UUID tenantId, UUID id) {
        return jdbc.sql(CURRENT + " AND e.id = :id")
                .param("tenant", tenantId)
                .param("id", id)
                .query((row, n) -> fixture(row))
                .optional();
    }

    @Override
    public Optional<Fixture> findRevision(UUID tenantId, UUID id, int revision) {
        return jdbc.sql("""
                        SELECT r.document FROM event e
                        JOIN event_revision r ON r.event_id = e.id
                        WHERE e.tenant_id = :tenant AND e.id = :id AND r.revision = :revision""")
                .param("tenant", tenantId)
                .param("id", id)
                .param("revision", revision)
                .query((row, n) -> fixture(row))
                .optional();
    }

    @Override
    public List<Revision> history(UUID tenantId, UUID id, int after, int limit) {
        return jdbc.sql("""
                        SELECT r.document, r.facts, r.previous_status, r.previous_scheduled_start, r.actor, r.reason,
                            r.recorded_at
                        FROM event e JOIN event_revision r ON r.event_id = e.id
                        WHERE e.tenant_id = :tenant AND e.id = :id AND r.revision > :after
                        ORDER BY r.revision LIMIT :limit""")
                .param("after", after)
                .param("limit", limit)
                .param("tenant", tenantId)
                .param("id", id)
                .query((row, n) -> {
                    String previous = row.getString("previous_status");
                    Timestamp previousStart = row.getTimestamp("previous_scheduled_start");
                    return new Revision(
                            fixture(row),
                            new Change(
                                    List.of(row.getString("facts").split(",")),
                                    previous == null ? null : EventStatus.valueOf(previous),
                                    previousStart == null ? null : previousStart.toInstant(),
                                    row.getString("actor"),
                                    row.getString("reason"),
                                    row.getTimestamp("recorded_at").toInstant()));
                })
                .list();
    }

    /** Only fixed fragments are assembled, and only for the filters that are stated, so that plans use them. */
    @Override
    public List<Fixture> search(UUID tenantId, Criteria criteria) {
        List<String> conditions = new ArrayList<>();
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("tenant", tenantId);
        values.put("limit", criteria.limit());
        if (criteria.status() != null) {
            conditions.add("e.status = :status");
            values.put("status", criteria.status().name());
        }
        add(conditions, values, "e.sport_id = :sport", "sport", criteria.sportId());
        add(conditions, values, "e.competition_id = :competition", "competition", criteria.competitionId());
        add(conditions, values, "e.season_id = :season", "season", criteria.seasonId());
        add(conditions, values, "e.scheduled_start >= :from", "from", timestamp(criteria.startFrom()));
        add(conditions, values, "e.scheduled_start < :to", "to", timestamp(criteria.startTo()));
        if (criteria.afterId() != null) {
            conditions.add("(e.scheduled_start, e.id) > (:afterStart, :afterId)");
            values.put("afterStart", timestamp(criteria.afterStart()));
            values.put("afterId", criteria.afterId());
        }
        StringBuilder sql = new StringBuilder(CURRENT);
        conditions.forEach(condition -> sql.append(" AND ").append(condition));
        sql.append(" ORDER BY e.scheduled_start, e.id LIMIT :limit");
        return jdbc.sql(sql.toString())
                .params(values)
                .query((row, n) -> fixture(row))
                .list();
    }

    private static void add(
            List<String> conditions, Map<String, Object> values, String condition, String name, Object value) {
        if (value != null) {
            conditions.add(condition);
            values.put(name, value);
        }
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private Fixture fixture(ResultSet row) throws SQLException {
        return FixtureDocumentMapper.fixture(json.readValue(row.getString("document"), FixtureDocument.class));
    }

    @Override
    public void lockRelationships(UUID tenantId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0)) IS NULL")
                .param("key", "event-relationship:" + tenantId)
                .query(Boolean.class)
                .single();
    }

    @Override
    public boolean isAncestor(UUID tenantId, UUID ancestorId, UUID descendantId) {
        return jdbc.sql("""
                        WITH RECURSIVE below(id) AS (
                            SELECT target_id FROM event_relationship
                            WHERE tenant_id = :tenant AND type = 'PARENT_CHILD' AND source_id = :ancestor
                            UNION
                            SELECT r.target_id FROM event_relationship r JOIN below b ON r.source_id = b.id
                            WHERE r.tenant_id = :tenant AND r.type = 'PARENT_CHILD')
                        SELECT EXISTS (SELECT 1 FROM below WHERE id = :descendant)""")
                .param("tenant", tenantId)
                .param("ancestor", ancestorId)
                .param("descendant", descendantId)
                .query(Boolean.class)
                .single();
    }

    @Override
    public boolean linked(UUID tenantId, RelationType type, UUID sourceId, UUID targetId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM event_relationship
                        WHERE tenant_id = :tenant AND type = :type AND source_id = :source
                            AND target_id = :target)""")
                .param("tenant", tenantId)
                .param("type", type.name())
                .param("source", sourceId)
                .param("target", targetId)
                .query(Boolean.class)
                .single();
    }

    @Override
    public void link(UUID tenantId, Relationship link, String actor, String reason, Instant at) {
        jdbc.sql("""
                        INSERT INTO event_relationship (id, tenant_id, type, source_id, target_id, actor, reason,
                            recorded_at)
                        VALUES (:id, :tenant, :type, :source, :target, :actor, :reason, :at)""")
                .param("id", link.id())
                .param("tenant", tenantId)
                .param("type", link.type().name())
                .param("source", link.sourceId())
                .param("target", link.targetId())
                .param("actor", actor)
                .param("reason", reason)
                .param("at", Timestamp.from(at))
                .update();
    }
}
