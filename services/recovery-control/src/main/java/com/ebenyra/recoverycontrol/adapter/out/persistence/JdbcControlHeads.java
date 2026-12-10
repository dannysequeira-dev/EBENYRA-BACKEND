package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.ControlHeads;
import com.ebenyra.recoverycontrol.domain.CheckpointSequence;
import com.ebenyra.recoverycontrol.domain.ControlHead;
import com.ebenyra.recoverycontrol.domain.ControlIdentity;
import com.ebenyra.recoverycontrol.domain.RecoveryEpoch;
import com.ebenyra.recoverycontrol.domain.RecoveryPhase;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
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
        return jdbc.sql("SELECT * FROM control_head WHERE singleton FOR UPDATE")
                .query(JdbcControlHeads::head)
                .optional();
    }

    @Override
    public void open(ControlIdentity identity, int trustVersion, long logSequence) {
        jdbc.sql("""
                        INSERT INTO control_head (environment, deployment, epoch, log_seq, phase, trust_version)
                        VALUES (:environment, :deployment, 0, :sequence, 'LEGACY', :version)""")
                .param("environment", identity.environment())
                .param("deployment", identity.deployment())
                .param("sequence", logSequence)
                .param("version", trustVersion)
                .update();
    }

    @Override
    public void advanceTrust(int trustVersion, long logSequence) {
        change("trust_version = :value", Map.of("value", trustVersion), logSequence);
    }

    @Override
    public void advanceCheckpoint(CheckpointSequence latest, long logSequence) {
        change("latest_checkpoint_seq = :value", Map.of("value", latest.value()), logSequence);
    }

    @Override
    public void fence(RecoveryEpoch epoch, UUID incident, long logSequence) {
        change(
                "phase = 'FENCING', intake = false, epoch = :epoch, incident_id = :incident",
                Map.of("epoch", epoch.value(), "incident", incident),
                logSequence);
    }

    @Override
    public void move(RecoveryPhase phase, long logSequence) {
        change("phase = :value", Map.of("value", phase.name()), logSequence);
    }

    @Override
    public void openIntake(long logSequence) {
        change("intake = true", Map.of(), logSequence);
    }

    /** @param assignments constant text of this class, with its values as parameters */
    private void change(String assignments, Map<String, ?> values, long logSequence) {
        int updated = jdbc.sql("UPDATE control_head SET " + assignments + ", log_seq = :sequence WHERE singleton")
                .params(values)
                .param("sequence", logSequence)
                .update();
        if (updated != 1) {
            throw new IllegalStateException("The control head is missing");
        }
    }

    private static ControlHead head(ResultSet row, int rowNumber) throws SQLException {
        return new ControlHead(
                new ControlIdentity(row.getString("environment"), row.getString("deployment")),
                new RecoveryEpoch(row.getLong("epoch")),
                new CheckpointSequence(row.getLong("latest_checkpoint_seq")),
                RecoveryPhase.valueOf(row.getString("phase")),
                row.getBoolean("intake"),
                Optional.ofNullable(row.getObject("incident_id", UUID.class)),
                Math.toIntExact(row.getLong("trust_version")));
    }
}
