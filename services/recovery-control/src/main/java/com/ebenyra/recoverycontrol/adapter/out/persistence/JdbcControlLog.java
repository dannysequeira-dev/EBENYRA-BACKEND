package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.ControlLog;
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
}
