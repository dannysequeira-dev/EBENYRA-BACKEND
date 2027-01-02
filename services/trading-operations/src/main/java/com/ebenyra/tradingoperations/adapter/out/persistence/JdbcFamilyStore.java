package com.ebenyra.tradingoperations.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.FamilyStore;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.FamilyConfig;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class JdbcFamilyStore implements FamilyStore {

    private final JdbcClient jdbc;

    public JdbcFamilyStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<FamilyConfig> latest(
            Scope scope, UUID profileId, UUID eventId, UUID templateId, String periodCode, String conditions) {
        return jdbc.sql("""
                        SELECT version, enabled, lines_above, lines_below, increment, min_line, max_line, model_id,
                            actor, reason, recorded_at
                        FROM trading_family_config
                        WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile AND event_id = :event
                            AND template_id = :template AND period_code = :period AND conditions = :conditions
                        ORDER BY version DESC LIMIT 1""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", profileId)
                .param("event", eventId)
                .param("template", templateId)
                .param("period", periodCode)
                .param("conditions", conditions)
                .query((row, n) -> new FamilyConfig(
                        profileId,
                        eventId,
                        templateId,
                        periodCode,
                        conditions,
                        row.getLong("version"),
                        row.getBoolean("enabled"),
                        row.getInt("lines_above"),
                        row.getInt("lines_below"),
                        row.getString("increment"),
                        row.getString("min_line"),
                        row.getString("max_line"),
                        row.getObject("model_id", UUID.class),
                        row.getString("actor"),
                        row.getString("reason"),
                        row.getTimestamp("recorded_at").toInstant()))
                .optional();
    }

    @Override
    public List<FamilyConfig> standing(Scope scope) {
        return jdbc.sql("""
                        SELECT DISTINCT ON (profile_id, event_id, template_id, period_code, conditions) *
                        FROM trading_family_config
                        WHERE tenant_id = :tenant AND book_id = :book
                        ORDER BY profile_id, event_id, template_id, period_code, conditions, version DESC
                        LIMIT 500""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query((row, n) -> new FamilyConfig(
                        row.getObject("profile_id", UUID.class),
                        row.getObject("event_id", UUID.class),
                        row.getObject("template_id", UUID.class),
                        row.getString("period_code"),
                        row.getString("conditions"),
                        row.getLong("version"),
                        row.getBoolean("enabled"),
                        row.getInt("lines_above"),
                        row.getInt("lines_below"),
                        row.getString("increment"),
                        row.getString("min_line"),
                        row.getString("max_line"),
                        row.getObject("model_id", UUID.class),
                        row.getString("actor"),
                        row.getString("reason"),
                        row.getTimestamp("recorded_at").toInstant()))
                .list();
    }

    @Override
    public boolean add(Scope scope, FamilyConfig config, Attribution by) {
        return JdbcInstructionStore.Originators.bind(jdbc.sql("""
                        INSERT INTO trading_family_config (tenant_id, book_id, profile_id, event_id, template_id,
                            period_code, conditions, version, enabled, lines_above, lines_below, increment, min_line,
                            max_line, model_id, actor, reason, recorded_at, originator_kind, originator_ref,
                            decision_id, grant_version)
                        VALUES (:tenant, :book, :profile, :event, :template, :period, :conditions, :version, :enabled,
                            :above, :below, :increment, :min, :max, :model, :actor, :reason, :recorded, :originatorKind,
                            :originatorRef, :decisionId, :grantVersion)
                        ON CONFLICT DO NOTHING"""), by)
                        .param("tenant", scope.tenantId())
                        .param("book", scope.bookId())
                        .param("profile", config.profileId())
                        .param("event", config.eventId())
                        .param("template", config.templateId())
                        .param("period", config.periodCode())
                        .param("conditions", config.conditions())
                        .param("version", config.version())
                        .param("enabled", config.enabled())
                        .param("above", config.above())
                        .param("below", config.below())
                        .param("increment", config.increment())
                        .param("min", config.minLine(), Types.VARCHAR)
                        .param("max", config.maxLine(), Types.VARCHAR)
                        .param("model", config.modelId(), Types.OTHER)
                        .param("actor", config.actor())
                        .param("reason", config.reason())
                        .param("recorded", Timestamp.from(config.recordedAt()))
                        .update()
                == 1;
    }

    @Override
    public List<Target> targets(int offset, int limit) {
        return jdbc.sql("""
                        SELECT DISTINCT tenant_id, book_id, profile_id, event_id FROM trading_family_config
                        ORDER BY tenant_id, book_id, profile_id, event_id OFFSET :offset LIMIT :limit""")
                .param("offset", offset)
                .param("limit", limit)
                .query((row, n) -> new Target(
                        new Scope(row.getObject("tenant_id", UUID.class), row.getObject("book_id", UUID.class)),
                        row.getObject("profile_id", UUID.class),
                        row.getObject("event_id", UUID.class)))
                .list();
    }
}
