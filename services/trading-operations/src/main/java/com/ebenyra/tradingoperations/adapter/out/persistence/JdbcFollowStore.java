package com.ebenyra.tradingoperations.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.FollowStore;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.FollowOrigin;
import com.ebenyra.tradingoperations.domain.FollowRule;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class JdbcFollowStore implements FollowStore {

    /** The newest version of every rule. */
    private static final String LATEST = """
            (SELECT DISTINCT ON (tenant_id, book_id, profile_id, event_id) *
             FROM trading_follow_rule
             ORDER BY tenant_id, book_id, profile_id, event_id, version DESC) r\s""";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcFollowStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void orderRuleChanges(UUID tenantId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", "follow-rules:" + tenantId)
                .query((row, n) -> 0)
                .single();
    }

    @Override
    public Optional<FollowRule> rule(Scope scope, UUID profileId, UUID eventId) {
        return target(scope, profileId, eventId, """
                        SELECT content FROM trading_follow_rule
                        WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile AND event_id = :event
                        ORDER BY version DESC LIMIT 1""")
                .query((row, n) -> json.readValue(row.getString("content"), FollowRule.class))
                .optional();
    }

    @Override
    public void add(Scope scope, FollowRule rule, Attribution by) {
        var source = rule.source();
        boolean book = source != null && source.kind() == FollowRule.Kind.BOOK;
        JdbcInstructionStore.Originators.bind(target(scope, rule.profileId(), rule.eventId(), """
                        INSERT INTO trading_follow_rule (tenant_id, book_id, profile_id, event_id, version, active,
                            source_book_id, source_profile_id, source_event_id, expires_at, content, originator_kind,
                            originator_ref, decision_id, grant_version)
                        VALUES (:tenant, :book, :profile, :event, :version, :active, :sourceBook, :sourceProfile,
                            :sourceEvent, :expires, CAST(:content AS json), :originatorKind, :originatorRef, :decisionId,
                            :grantVersion)"""), by)
                .param("version", rule.version())
                .param("active", rule.active())
                .param("sourceBook", book ? source.bookId() : null, Types.OTHER)
                .param("sourceProfile", book ? source.profileId() : null, Types.OTHER)
                .param("sourceEvent", book ? source.eventId() : null, Types.OTHER)
                .param("expires", Timestamp.from(rule.expiresAt()))
                .param("content", json.writeValueAsString(rule))
                .update();
    }

    @Override
    public boolean followsBook(Scope scope, UUID profileId, UUID eventId, Instant now) {
        return target(scope, profileId, eventId, "SELECT count(*) FROM " + LATEST + """
                         WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile AND event_id = :event
                            AND active AND expires_at > :now AND source_book_id IS NOT NULL""")
                        .param("now", Timestamp.from(now))
                        .query(Long.class)
                        .single()
                > 0;
    }

    @Override
    public boolean followed(Scope scope, UUID profileId, UUID eventId, Instant now) {
        return target(scope, profileId, eventId, "SELECT count(*) FROM " + LATEST + """
                         WHERE tenant_id = :tenant AND source_book_id = :book AND source_profile_id = :profile
                            AND source_event_id = :event AND active AND expires_at > :now""")
                        .param("now", Timestamp.from(now))
                        .query(Long.class)
                        .single()
                > 0;
    }

    @Override
    public int count(Scope scope, Instant now) {
        return jdbc.sql("SELECT count(*) FROM " + LATEST + """
                         WHERE tenant_id = :tenant AND book_id = :book AND active AND expires_at > :now""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("now", Timestamp.from(now))
                .query(Integer.class)
                .single();
    }

    @Override
    public List<FollowRule> standing(Scope scope, Instant now) {
        return jdbc.sql("SELECT content FROM " + LATEST + """
                         WHERE tenant_id = :tenant AND book_id = :book AND active AND expires_at > :now
                        ORDER BY profile_id, event_id LIMIT 200""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("now", Timestamp.from(now))
                .query((row, n) -> json.readValue(row.getString("content"), FollowRule.class))
                .list();
    }

    @Override
    public List<Following> following(Instant now, int offset, int limit) {
        return jdbc.sql("SELECT tenant_id, book_id, content FROM " + LATEST + """
                         WHERE active AND expires_at > :now
                        ORDER BY tenant_id, book_id, profile_id, event_id OFFSET :offset LIMIT :limit""")
                .param("now", Timestamp.from(now))
                .param("offset", offset)
                .param("limit", limit)
                .query((row, n) -> new Following(
                        new Scope(row.getObject("tenant_id", UUID.class), row.getObject("book_id", UUID.class)),
                        json.readValue(row.getString("content"), FollowRule.class)))
                .list();
    }

    @Override
    public void originated(Scope scope, UUID instructionId, FollowOrigin origin) {
        target(scope, origin.profileId(), origin.eventId(), """
                        INSERT INTO trading_follow_instruction (instruction_id, tenant_id, book_id, profile_id,
                            event_id, content)
                        VALUES (:instruction, :tenant, :book, :profile, :event, CAST(:content AS json))""")
                .param("instruction", instructionId)
                .param("content", json.writeValueAsString(origin))
                .update();
    }

    @Override
    public Optional<FollowOrigin> origin(UUID instructionId) {
        return jdbc.sql("SELECT content FROM trading_follow_instruction WHERE instruction_id = :instruction")
                .param("instruction", instructionId)
                .query((row, n) -> json.readValue(row.getString("content"), FollowOrigin.class))
                .optional();
    }

    @Override
    public Map<UUID, FollowOrigin.Input> used(Scope scope, UUID profileId, UUID eventId) {
        return target(scope, profileId, eventId, """
                        SELECT f.content FROM trading_follow_instruction f
                        JOIN trading_instruction i ON i.id = f.instruction_id
                        WHERE f.tenant_id = :tenant AND f.book_id = :book AND f.profile_id = :profile
                            AND f.event_id = :event AND i.refusal_code IS DISTINCT FROM 'BOOK_BLOCKED'
                            AND i.refusal_code IS DISTINCT FROM 'AUTHOR_NOT_AUTHORIZED' AND i.end_cause IS NULL
                        ORDER BY f.sequence DESC LIMIT 1""")
                .query((row, n) -> json.readValue(row.getString("content"), FollowOrigin.class)
                        .inputs())
                .optional()
                .orElse(Map.of());
    }

    @Override
    public Blocked blocked(Scope scope, UUID profileId, UUID eventId) {
        var newest = target(scope, profileId, eventId, """
                        SELECT i.refusal_code, i.decided_at FROM trading_follow_instruction f
                        JOIN trading_instruction i ON i.id = f.instruction_id
                        WHERE f.tenant_id = :tenant AND f.book_id = :book AND f.profile_id = :profile
                            AND f.event_id = :event
                        ORDER BY f.sequence DESC LIMIT 20""")
                .query((row, n) -> "BOOK_BLOCKED".equals(row.getString("refusal_code"))
                        ? row.getTimestamp("decided_at").toInstant()
                        : Instant.MAX)
                .list();
        int inARow = 0;
        while (inARow < newest.size() && !Instant.MAX.equals(newest.get(inARow))) {
            inARow++;
        }
        return new Blocked(inARow, inARow == 0 ? Instant.MIN : newest.getFirst());
    }

    @Override
    public Optional<Instant> instructedByTrader(Scope scope, UUID profileId, List<UUID> marketIds) {
        return jdbc.sql("""
                        SELECT i.received_at FROM trading_instruction_market m
                        JOIN trading_instruction i ON i.id = m.instruction_id
                        WHERE m.tenant_id = :tenant AND m.book_id = :book AND m.market_id IN (:markets)
                            AND i.content ->> 'profileId' = :profile AND i.content ->> 'type' NOT IN ('FOLLOW_SOURCE', 'RECALCULATION')
                        ORDER BY i.received_at DESC LIMIT 1""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("markets", marketIds)
                .param("profile", profileId.toString())
                .query((row, n) -> row.getTimestamp("received_at").toInstant())
                .optional();
    }

    @Override
    public boolean sent(UUID instructionId) {
        return jdbc.sql("SELECT count(*) FROM trading_publication_sent WHERE instruction_id = :instruction")
                        .param("instruction", instructionId)
                        .query(Long.class)
                        .single()
                > 0;
    }

    @Override
    public void markSent(UUID instructionId) {
        jdbc.sql("INSERT INTO trading_publication_sent (instruction_id) VALUES (:instruction)")
                .param("instruction", instructionId)
                .update();
    }

    @Override
    public boolean skipped(Scope scope, FollowRule rule, String inputs, String code) {
        return target(scope, rule.profileId(), rule.eventId(), """
                        INSERT INTO trading_follow_skip (tenant_id, book_id, profile_id, event_id, rule_version, inputs,
                            code)
                        VALUES (:tenant, :book, :profile, :event, :version, :inputs, :code) ON CONFLICT DO NOTHING""")
                        .param("version", rule.version())
                        .param("inputs", inputs)
                        .param("code", code)
                        .update()
                > 0;
    }

    @Override
    public List<Skip> skips(Scope scope, UUID profileId, UUID eventId, int limit) {
        return target(scope, profileId, eventId, """
                        SELECT rule_version, code, recorded_at FROM trading_follow_skip
                        WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile AND event_id = :event
                        ORDER BY recorded_at DESC LIMIT :limit""")
                .param("limit", limit)
                .query((row, n) -> new Skip(
                        row.getLong("rule_version"),
                        row.getString("code"),
                        row.getTimestamp("recorded_at").toInstant()))
                .list();
    }

    private JdbcClient.StatementSpec target(Scope scope, UUID profileId, UUID eventId, String sql) {
        return jdbc.sql(sql)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", profileId)
                .param("event", eventId);
    }
}
