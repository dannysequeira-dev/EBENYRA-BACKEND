package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.ControlHeads;
import com.ebenyra.recoverycontrol.domain.ControlHead;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcControlHeads implements ControlHeads {

    private final JdbcClient jdbc;

    public JdbcControlHeads(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<ControlHead> lock() {
        // A row lock cannot cover a row that does not exist yet.
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('ebenyra.control_head'))")
                .query((row, n) -> n)
                .list();
        return jdbc.sql("SELECT environment, deployment FROM control_head WHERE singleton FOR UPDATE")
                .query((row, n) -> new ControlHead(row.getString("environment"), row.getString("deployment")))
                .optional();
    }

    @Override
    public void open(ControlHead head, int trustVersion, long logSequence) {
        jdbc.sql("""
                        INSERT INTO control_head (environment, deployment, epoch, log_seq, phase, trust_version)
                        VALUES (:environment, :deployment, 0, :sequence, 'LEGACY', :version)""")
                .param("environment", head.environment())
                .param("deployment", head.deployment())
                .param("sequence", logSequence)
                .param("version", trustVersion)
                .update();
    }

    @Override
    public void advanceTrust(int trustVersion, long logSequence) {
        int updated = jdbc.sql("""
                        UPDATE control_head SET trust_version = :version, log_seq = :sequence WHERE singleton""")
                .param("version", trustVersion)
                .param("sequence", logSequence)
                .update();
        if (updated != 1) {
            throw new IllegalStateException("The control head is missing");
        }
    }
}
