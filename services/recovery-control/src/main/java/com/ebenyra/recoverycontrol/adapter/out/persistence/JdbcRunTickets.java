package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.RunTickets;
import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The database refuses a ticket that is not exactly one above the highest of its scope. */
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
        jdbc.sql("""
                        INSERT INTO run_ticket (incident_id, scope, run_sequence, log_seq)
                        VALUES (:incident, :scope, :sequence, :log)""")
                .param("incident", incident)
                .param("scope", scope)
                .param("sequence", runSequence)
                .param("log", logSequence)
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
