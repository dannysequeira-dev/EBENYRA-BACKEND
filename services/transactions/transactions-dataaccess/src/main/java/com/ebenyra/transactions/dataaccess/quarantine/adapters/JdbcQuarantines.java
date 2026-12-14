package com.ebenyra.transactions.dataaccess.quarantine.adapters;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.transactions.dataaccess.quarantine.entities.QuarantineRow;
import com.ebenyra.transactions.dataaccess.quarantine.mappers.QuarantineRowMapper;
import com.ebenyra.transactions.domain.core.entities.Quarantine;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Quarantines;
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
        return QuarantineRowMapper.toDomain(new QuarantineRow(
                row.getString("finding_id"),
                row.getObject("incident_id", UUID.class),
                row.getLong("epoch"),
                row.getString("category"),
                row.getObject("subject", UUID.class),
                row.getObject("expected_operation_id", UUID.class),
                row.getString("intent_hash")));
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
        QuarantineRow row = QuarantineRowMapper.toRow(quarantine);
        int inserted = jdbc.sql("""
                        INSERT INTO recovery_quarantine (finding_id, incident_id, epoch, category, subject,
                            expected_operation_id, intent_hash)
                        VALUES (:finding, :incident, :epoch, :category, :subject, :expected, :hash)
                        ON CONFLICT DO NOTHING""")
                .param("finding", row.findingId())
                .param("incident", row.incidentId())
                .param("epoch", row.epoch())
                .param("category", row.category())
                .param("subject", row.subject())
                .param("expected", row.expectedOperation())
                .param("hash", row.intentHash())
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
