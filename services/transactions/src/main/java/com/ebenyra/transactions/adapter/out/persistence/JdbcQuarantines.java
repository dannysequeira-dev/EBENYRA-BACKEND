package com.ebenyra.transactions.adapter.out.persistence;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.transactions.application.port.Quarantines;
import com.ebenyra.transactions.domain.Quarantine;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** All SQL of the quarantine. */
@Repository
public class JdbcQuarantines implements Quarantines {

    private final JdbcClient jdbc;

    public JdbcQuarantines(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Quarantine map(java.sql.ResultSet row, int n) throws java.sql.SQLException {
        return new Quarantine(
                row.getString("finding_id"),
                row.getObject("incident_id", UUID.class),
                row.getLong("epoch"),
                Quarantine.Category.valueOf(row.getString("category")),
                row.getObject("subject", UUID.class),
                row.getObject("expected_operation_id", UUID.class),
                row.getString("intent_hash"));
    }

    @Override
    public List<Quarantine> concerning(UUID operationId, UUID reservationId) {
        return jdbc.sql("""
                        SELECT * FROM recovery_quarantine
                        WHERE (category IN ('OPERATION', 'LEGACY') AND subject = :operation)
                            OR (category = 'RESERVATION' AND subject = CAST(:reservation AS uuid))""")
                .param("operation", operationId)
                .param("reservation", reservationId)
                .query(JdbcQuarantines::map)
                .list();
    }

    @Override
    public Optional<Quarantine> find(String findingId) {
        return jdbc.sql("SELECT * FROM recovery_quarantine WHERE finding_id = :finding")
                .param("finding", findingId)
                .query(JdbcQuarantines::map)
                .optional();
    }

    @Override
    public boolean add(Quarantine quarantine) {
        int inserted = jdbc.sql("""
                        INSERT INTO recovery_quarantine (finding_id, incident_id, epoch, category, subject,
                            expected_operation_id, intent_hash)
                        VALUES (:finding, :incident, :epoch, :category, :subject, :expected, :hash)
                        ON CONFLICT DO NOTHING""")
                .param("finding", quarantine.findingId())
                .param("incident", quarantine.incidentId())
                .param("epoch", quarantine.epoch())
                .param("category", quarantine.category().name())
                .param("subject", quarantine.subject())
                .param("expected", quarantine.expectedOperation())
                .param("hash", quarantine.intentHash())
                .update();
        if (inserted == 1) {
            return true;
        }
        Optional<Quarantine> kept = jdbc.sql("""
                        SELECT * FROM recovery_quarantine
                        WHERE finding_id = :finding""")
                .param("finding", quarantine.findingId())
                .query(JdbcQuarantines::map)
                .optional();
        boolean same = kept.filter(existing -> existing.findingId().equals(quarantine.findingId())
                        && existing.incidentId().equals(quarantine.incidentId())
                        && existing.expectedOperation().equals(quarantine.expectedOperation())
                        && existing.intentHash().equals(quarantine.intentHash())
                        && existing.category() == quarantine.category()
                        && existing.subject().equals(quarantine.subject()))
                .isPresent();
        if (!same) {
            throw Problem.conflict("QUARANTINE_CONFLICT", "The finding is quarantined otherwise");
        }
        return false;
    }
}
