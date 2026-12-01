package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.GateAcknowledgements;
import com.ebenyra.recoverycontrol.domain.GateReport;
import com.ebenyra.recoverycontrol.domain.Participant;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcGateAcknowledgements implements GateAcknowledgements {

    private final JdbcClient jdbc;

    public JdbcGateAcknowledgements(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void keep(UUID incident, GateReport report, Instant now) {
        jdbc.sql("""
                        INSERT INTO lease_ack (incident_id, service, gate_epoch, gate_phase, acked_at)
                        VALUES (:incident, :service, :epoch, :phase, :now)
                        ON CONFLICT (incident_id, service, gate_phase) DO NOTHING""")
                .param("incident", incident)
                .param("service", report.service().code())
                .param("epoch", report.gateEpoch())
                .param("phase", report.gatePhase().name())
                .param("now", Timestamp.from(now))
                .update();
    }

    @Override
    public Set<Participant> reported(UUID incident, GateReport.GatePhase phase) {
        return jdbc
                .sql("SELECT service FROM lease_ack WHERE incident_id = :incident AND gate_phase = :phase")
                .param("incident", incident)
                .param("phase", phase.name())
                .query(String.class)
                .list()
                .stream()
                .flatMap(code -> Participant.of(code).stream())
                .collect(Collectors.toSet());
    }
}
