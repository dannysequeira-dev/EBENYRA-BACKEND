package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.domain.LogPosition;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The database numbers and chains every entry, so a writer cannot choose either. */
@Repository
public class JdbcControlLog implements ControlLog {

    private final JdbcClient jdbc;

    public JdbcControlLog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public long enter(String kind, byte[] body, String actor) {
        return jdbc.sql("INSERT INTO control_log (kind, body, actor) VALUES (:kind, :body, :actor) RETURNING seq")
                .param("kind", kind)
                .param("body", body)
                .param("actor", actor)
                .query(Long.class)
                .single();
    }

    @Override
    public java.util.Optional<String> digestAt(long sequence) {
        return jdbc.sql("SELECT entry_digest FROM control_log WHERE seq = :seq")
                .param("seq", sequence)
                .query(String.class)
                .optional();
    }

    @Override
    public LogPosition latest() {
        return jdbc.sql("SELECT seq, entry_digest FROM control_log ORDER BY seq DESC LIMIT 1")
                .query((row, n) -> new LogPosition(row.getLong("seq"), row.getString("entry_digest")))
                .single();
    }
}
