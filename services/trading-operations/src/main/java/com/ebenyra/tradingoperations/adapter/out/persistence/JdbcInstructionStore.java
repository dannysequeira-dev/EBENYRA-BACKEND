package com.ebenyra.tradingoperations.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.tradingoperations.application.port.InstructionStore;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.EventControl;
import com.ebenyra.tradingoperations.domain.HistoryQuery;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MainLine;
import com.ebenyra.tradingoperations.domain.Priced;
import com.ebenyra.tradingoperations.domain.Transition;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** The instruction as received is never rewritten: its decision has columns of its own. */
@Component
public class JdbcInstructionStore implements InstructionStore {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcInstructionStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    private static final String COLUMNS = "content, state, refusal_code, generation_id, prices, decided_at";

    @Override
    public boolean insert(Scope scope, Instruction instruction, Attribution by) {
        String sql = "INSERT INTO trading_instruction (id, tenant_id, book_id, idempotency_key, state, received_at,"
                + " content, " + Originators.COLUMNS + ") VALUES (:id, :tenant, :book, :key, 'RECEIVED', :received,"
                + " CAST(:content AS json), " + Originators.VALUES + ") ON CONFLICT DO NOTHING";
        boolean inserted = Originators.bind(statement(scope, sql), by)
                        .param("id", instruction.id())
                        .param("key", instruction.idempotencyKey())
                        .param("received", Timestamp.from(instruction.receivedAt()))
                        .param("content", json.writeValueAsString(instruction))
                        .update()
                == 1;
        if (inserted) {
            instruction
                    .markets()
                    .forEach(change -> statement(scope, """
                            INSERT INTO trading_instruction_market (tenant_id, book_id, market_id, instruction_id)
                            VALUES (:tenant, :book, :market, :id)""")
                            .param("market", change.marketId())
                            .param("id", instruction.id())
                            .update());
            record(instruction, instruction.actor());
        }
        return inserted;
    }

    @Override
    public Optional<String> originator(UUID instructionId) {
        return jdbc.sql("SELECT originator_ref FROM trading_instruction WHERE id = :id AND originator_ref IS NOT NULL")
                .param("id", instructionId)
                .query(String.class)
                .optional();
    }

    @Override
    public void endedWaiting(Scope scope, UUID instructionId) {
        statement(scope, """
                        UPDATE trading_instruction SET end_cause = 'AUTHORITY_WAIT'
                        WHERE tenant_id = :tenant AND book_id = :book AND id = :id""").param("id", instructionId).update();
    }

    @Override
    public List<Priced> abandoned(Scope scope, UUID profileId, UUID eventId) {
        return statement(scope, "SELECT " + COLUMNS + """
                         FROM trading_instruction
                        WHERE tenant_id = :tenant AND book_id = :book AND end_cause = 'AUTHORITY_WAIT'
                            AND generation_id IS NOT NULL AND content ->> 'profileId' = :profile
                            AND content -> 'publication' ->> 'eventId' = :event
                        ORDER BY sequence DESC LIMIT 5""")
                .param("profile", profileId.toString())
                .param("event", eventId.toString())
                .query((row, n) -> instruction(row))
                .list()
                .stream()
                .flatMap(instruction -> instruction.prices().stream())
                .toList();
    }

    @Override
    public Optional<Instruction> byKey(Scope scope, String idempotencyKey) {
        return statement(scope, "SELECT " + COLUMNS + """
                         FROM trading_instruction
                        WHERE tenant_id = :tenant AND book_id = :book AND idempotency_key = :key""")
                .param("key", idempotencyKey)
                .query((row, n) -> instruction(row))
                .optional();
    }

    @Override
    public Optional<Instruction> byId(Scope scope, UUID id) {
        return statement(scope, "SELECT " + COLUMNS + """
                         FROM trading_instruction
                        WHERE tenant_id = :tenant AND book_id = :book AND id = :id""")
                .param("id", id)
                .query((row, n) -> instruction(row))
                .optional();
    }

    @Override
    public boolean decide(Scope scope, Instruction instruction, String actor) {
        boolean decided = statement(scope, """
                                UPDATE trading_instruction SET state = :state, refusal_code = :code,
                                    generation_id = :generation, prices = CAST(:prices AS json), decided_at = :decided
                                WHERE tenant_id = :tenant AND book_id = :book AND id = :id AND state = 'RECEIVED'""")
                        .param("id", instruction.id())
                        .param("state", instruction.state().name())
                        .param("code", instruction.refusalCode(), java.sql.Types.VARCHAR)
                        .param("generation", instruction.generationId(), java.sql.Types.OTHER)
                        .param(
                                "prices",
                                instruction.generationId() == null
                                        ? null
                                        : json.writeValueAsString(instruction.prices()),
                                java.sql.Types.VARCHAR)
                        .param("decided", Timestamp.from(instruction.decidedAt()))
                        .update()
                == 1;
        if (decided) {
            record(instruction, actor);
        }
        return decided;
    }

    @Override
    public boolean settle(Scope scope, Instruction instruction, String actor) {
        boolean settled = statement(scope, """
                                UPDATE trading_instruction SET state = :state, refusal_code = :code
                                WHERE tenant_id = :tenant AND book_id = :book AND id = :id
                                    AND state = 'PUBLICATION_PENDING'""")
                        .param("id", instruction.id())
                        .param("state", instruction.state().name())
                        .param("code", instruction.refusalCode(), java.sql.Types.VARCHAR)
                        .update()
                == 1;
        if (settled) {
            record(instruction, actor);
        }
        return settled;
    }

    @Override
    public Optional<Instruction> lastApplied(Scope scope, UUID profileId, UUID eventId) {
        return statement(scope, "SELECT " + COLUMNS + """
                         FROM trading_instruction
                        WHERE tenant_id = :tenant AND book_id = :book AND state = 'APPLIED'
                            AND content ->> 'profileId' = :profile
                            AND content -> 'publication' ->> 'eventId' = :event
                        ORDER BY sequence DESC LIMIT 1""")
                .param("profile", profileId.toString())
                .param("event", eventId.toString())
                .query((row, n) -> instruction(row))
                .optional();
    }

    @Override
    public List<Open> unsettled(int limit) {
        return jdbc.sql("SELECT tenant_id, book_id, " + COLUMNS + """
                         FROM trading_instruction
                        WHERE state IN ('RECEIVED', 'PUBLICATION_PENDING') AND content ->> 'publication' IS NOT NULL
                        ORDER BY sequence LIMIT :limit""")
                .param("limit", limit)
                .query((row, n) -> new Open(
                        new Scope(row.getObject("tenant_id", UUID.class), row.getObject("book_id", UUID.class)),
                        instruction(row)))
                .list();
    }

    @Override
    public Optional<MainLine> mainLine(Scope scope, UUID profileId, UUID eventId, String familyId) {
        return mainLines(scope, profileId, eventId).stream()
                .filter(line -> line.familyId().equals(familyId))
                .findFirst();
    }

    @Override
    public List<MainLine> mainLines(Scope scope, UUID profileId, UUID eventId) {
        return statement(scope, """
                        SELECT DISTINCT ON (family_id) family_id, revision, market_id, instruction_id
                        FROM trading_main_line
                        WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile
                            AND event_id = :event
                        ORDER BY family_id, revision DESC""")
                .param("profile", profileId)
                .param("event", eventId)
                .query((row, n) -> new MainLine(
                        profileId,
                        eventId,
                        row.getString("family_id"),
                        row.getLong("revision"),
                        row.getObject("market_id", UUID.class),
                        row.getObject("instruction_id", UUID.class)))
                .list();
    }

    @Override
    public void add(Scope scope, MainLine mainLine) {
        statement(scope, """
                        INSERT INTO trading_main_line (tenant_id, book_id, profile_id, event_id, family_id, revision,
                            market_id, instruction_id)
                        VALUES (:tenant, :book, :profile, :event, :family, :revision, :market, :instruction)""")
                .param("profile", mainLine.profileId())
                .param("event", mainLine.eventId())
                .param("family", mainLine.familyId())
                .param("revision", mainLine.revision())
                .param("market", mainLine.marketId())
                .param("instruction", mainLine.instructionId())
                .update();
    }

    @Override
    public EventControl control(Scope scope, UUID profileId, UUID eventId) {
        statement(scope, """
                        INSERT INTO trading_event_control (tenant_id, book_id, profile_id, event_id, members)
                        VALUES (:tenant, :book, :profile, :event, CAST('[]' AS json)) ON CONFLICT DO NOTHING""")
                .param("profile", profileId)
                .param("event", eventId)
                .update();
        return statement(scope, """
                        SELECT active_instruction_id, members FROM trading_event_control
                        WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile
                            AND event_id = :event FOR UPDATE""")
                .param("profile", profileId)
                .param("event", eventId)
                .query((row, n) -> new EventControl(
                        row.getObject("active_instruction_id", UUID.class),
                        List.of(json.readValue(row.getString("members"), UUID[].class))))
                .single();
    }

    @Override
    public void control(Scope scope, UUID profileId, UUID eventId, EventControl control) {
        statement(scope, """
                        UPDATE trading_event_control SET active_instruction_id = :active,
                            members = CAST(:members AS json)
                        WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile
                            AND event_id = :event""")
                .param("profile", profileId)
                .param("event", eventId)
                .param("active", control.activeInstructionId(), java.sql.Types.OTHER)
                .param("members", json.writeValueAsString(control.members()))
                .update();
    }

    @Override
    public List<Instruction> history(Scope scope, HistoryQuery query, int limit) {
        return statement(scope, "SELECT " + COLUMNS + """
                         FROM trading_instruction i
                        WHERE i.tenant_id = :tenant AND i.book_id = :book
                            AND (CAST(:market AS uuid) IS NULL OR EXISTS (
                                SELECT 1 FROM trading_instruction_market m
                                WHERE m.tenant_id = :tenant AND m.book_id = :book AND m.instruction_id = i.id
                                    AND m.market_id = CAST(:market AS uuid)))
                            AND (CAST(:profile AS text) IS NULL OR i.content ->> 'profileId' = :profile)
                            AND (CAST(:event AS text) IS NULL
                                OR i.content -> 'publication' ->> 'eventId' = :event
                                OR EXISTS (SELECT 1 FROM json_array_elements(i.prices) price
                                    WHERE price ->> 'eventId' = :event))
                            AND (CAST(:source AS text) IS NULL OR EXISTS (
                                SELECT 1 FROM json_array_elements(i.content -> 'markets') change
                                WHERE change ->> 'source' = :source))
                            AND (CAST(:from AS timestamptz) IS NULL OR i.received_at >= CAST(:from AS timestamptz))
                            AND (CAST(:until AS timestamptz) IS NULL OR i.received_at < CAST(:until AS timestamptz))
                            AND i.sequence > COALESCE(
                                (SELECT sequence FROM trading_instruction
                                    WHERE tenant_id = :tenant AND book_id = :book AND id = :after), 0)
                        ORDER BY i.sequence LIMIT :limit""")
                .param("market", query.marketId(), java.sql.Types.OTHER)
                .param("profile", text(query.profileId()), java.sql.Types.VARCHAR)
                .param("event", text(query.eventId()), java.sql.Types.VARCHAR)
                .param("source", query.source(), java.sql.Types.VARCHAR)
                .param("from", time(query.from()), java.sql.Types.TIMESTAMP)
                .param("until", time(query.until()), java.sql.Types.TIMESTAMP)
                .param("after", query.after(), java.sql.Types.OTHER)
                .param("limit", limit)
                .query((row, n) -> instruction(row))
                .list();
    }

    private static String text(UUID id) {
        return id == null ? null : id.toString();
    }

    private static Timestamp time(Instant at) {
        return at == null ? null : Timestamp.from(at);
    }

    @Override
    public List<Transition> transitions(Scope scope, Instant since, long after, int limit) {
        return statement(scope, """
                        SELECT t.sequence, t.state AS transition_state, t.code, t.actor, t.recorded_at, i.content,
                            i.state, i.refusal_code, i.generation_id, i.prices, i.decided_at
                        FROM trading_transition t JOIN trading_instruction i ON i.id = t.instruction_id
                        WHERE i.tenant_id = :tenant AND i.book_id = :book AND t.recorded_at >= :since
                            AND t.sequence > :after
                        ORDER BY t.sequence LIMIT :limit""")
                .param("since", Timestamp.from(since))
                .param("after", after)
                .param("limit", limit)
                .query((row, n) -> new Transition(
                        row.getLong("sequence"),
                        Instruction.State.valueOf(row.getString("transition_state")),
                        row.getString("code"),
                        row.getString("actor"),
                        row.getTimestamp("recorded_at").toInstant(),
                        instruction(row)))
                .list();
    }

    private void record(Instruction instruction, String actor) {
        jdbc.sql("""
                        INSERT INTO trading_transition (instruction_id, state, code, actor, correlation_id,
                            originator_kind, originator_ref, decision_id, grant_version)
                        SELECT id, :state, :code, :actor, :correlation, originator_kind, originator_ref, decision_id,
                            grant_version
                        FROM trading_instruction WHERE id = :id""")
                .param("id", instruction.id())
                .param("state", instruction.state().name())
                .param("code", instruction.refusalCode(), java.sql.Types.VARCHAR)
                .param("actor", actor)
                .param("correlation", MDC.get(CorrelationFilter.MDC_KEY), java.sql.Types.VARCHAR)
                .update();
    }

    private JdbcClient.StatementSpec statement(Scope scope, String sql) {
        return jdbc.sql(sql).param("tenant", scope.tenantId()).param("book", scope.bookId());
    }

    private Instruction instruction(ResultSet row) throws SQLException {
        Instruction received = json.readValue(row.getString("content"), Instruction.class);
        return switch (Instruction.State.valueOf(row.getString("state"))) {
            case RECEIVED -> received;
            case REJECTED -> received.rejected(row.getString("refusal_code"), decidedAt(row));
            case CALCULATED, PUBLICATION_PENDING -> priced(row, received);
            case APPLIED -> priced(row, received).applied();
            case FAILED -> priced(row, received).failed(row.getString("refusal_code"));
        };
    }

    private Instruction priced(ResultSet row, Instruction received) throws SQLException {
        return received.calculated(
                row.getObject("generation_id", UUID.class),
                List.of(json.readValue(row.getString("prices"), Priced[].class)),
                decidedAt(row));
    }

    private static Instant decidedAt(ResultSet row) throws SQLException {
        return row.getTimestamp("decided_at").toInstant();
    }

    /** The four attribution columns of a row. */
    static final class Originators {

        static final String COLUMNS = "originator_kind, originator_ref, decision_id, grant_version";
        static final String VALUES = ":originatorKind, :originatorRef, :decisionId, :grantVersion";

        private Originators() {}

        static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec statement, Attribution by) {
            return statement
                    .param("originatorKind", by == null ? null : by.kind(), Types.VARCHAR)
                    .param("originatorRef", by == null ? null : by.subject(), Types.VARCHAR)
                    .param("decisionId", by == null ? null : by.decisionId(), Types.OTHER)
                    .param("grantVersion", by == null ? null : by.grantVersion(), Types.BIGINT);
        }
    }
}
