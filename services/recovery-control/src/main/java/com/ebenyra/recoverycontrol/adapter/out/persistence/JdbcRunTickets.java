package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.RunTickets;
import com.ebenyra.recoverycontrol.domain.RunTicketLimitExceeded;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The database refuses a ticket that is not exactly one above the highest of its scope, and one beyond the bounds that
 * it holds in {@code recovery_limits} (error codes RT001 and RT002).
 */
@Repository
public class JdbcRunTickets implements RunTickets {

    private final JdbcClient jdbc;

    public JdbcRunTickets(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public long next(UUID incident, String scope) {
        return jdbc.sql("""
                        SELECT coalesce(max(run_sequence), 0) + 1 FROM run_ticket
                        WHERE incident_id = :incident AND scope = :scope""")
                .param("incident", incident)
                .param("scope", scope)
                .query(Long.class)
                .single();
    }

    @Override
    public void issue(UUID incident, String scope, long runSequence, long logSequence) {
        try {
            jdbc.sql("""
                            INSERT INTO run_ticket (incident_id, scope, run_sequence, log_seq)
                            VALUES (:incident, :scope, :sequence, :log)""")
                    .param("incident", incident)
                    .param("scope", scope)
                    .param("sequence", runSequence)
                    .param("log", logSequence)
                    .update();
        } catch (DataAccessException refused) {
            for (Throwable cause = refused; cause != null; cause = cause.getCause()) {
                if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                    switch (sql.getSQLState()) {
                        case "RT001" ->
                            throw new RunTicketLimitExceeded(
                                    RunTicketLimitExceeded.Limit.OUTSTANDING_TICKETS,
                                    -1,
                                    "The scope has the most outstanding tickets that an incident allows: keep a run"
                                            + " under the newest ticket");
                        case "RT002" ->
                            throw new RunTicketLimitExceeded(
                                    RunTicketLimitExceeded.Limit.TICKETS_PER_SCOPE,
                                    -1,
                                    "The scope has taken the most tickets that an incident allows");
                        default -> {
                            // Not a limit: the failure is the caller's.
                        }
                    }
                }
            }
            throw refused;
        }
    }

    @Override
    public Standing standing(UUID incident, String scope) {
        return jdbc.sql("""
                        SELECT (SELECT coalesce(max(run_sequence), 0) FROM run_ticket
                                WHERE incident_id = :incident AND scope = :scope) AS highest,
                               (SELECT coalesce(max(run_sequence), 0) FROM incident_evidence
                                WHERE incident_id = :incident AND run_scope = :scope
                                  AND statement_version = 2) AS kept""")
                .param("incident", incident)
                .param("scope", scope)
                .query((row, n) -> new Standing(row.getLong("highest"), row.getLong("kept")))
                .single();
    }

    @Override
    public Optional<Instant> lastRefusalLogged(UUID incident, String scope) {
        return jdbc.sql("""
                        SELECT max(logged_at) FROM run_ticket_refusal WHERE incident_id = :incident AND scope = :scope""")
                .param("incident", incident)
                .param("scope", scope)
                .query((row, n) -> {
                    Timestamp latest = row.getTimestamp(1);
                    return Optional.ofNullable(latest).map(Timestamp::toInstant);
                })
                .single();
    }

    @Override
    public void recordRefusal(UUID incident, String scope, long logSequence, String limit, long highest, Instant at) {
        jdbc.sql("""
                        INSERT INTO run_ticket_refusal (incident_id, scope, log_seq, limit_name, highest_ticket, logged_at)
                        VALUES (:incident, :scope, :log, :limit, :highest, :at)""")
                .param("incident", incident)
                .param("scope", scope)
                .param("log", logSequence)
                .param("limit", limit)
                .param("highest", highest)
                .param("at", Timestamp.from(at))
                .update();
    }

    @Override
    public OptionalLong highest(UUID incident, String scope) {
        return jdbc.sql("""
                        SELECT max(run_sequence) FROM run_ticket WHERE incident_id = :incident AND scope = :scope""")
                .param("incident", incident)
                .param("scope", scope)
                .query((row, n) -> {
                    long value = row.getLong(1);
                    return row.wasNull() ? OptionalLong.empty() : OptionalLong.of(value);
                })
                .single();
    }
}
