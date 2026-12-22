package com.ebenyra.transactions.dataaccess.quarantine.adapters;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.transactions.dataaccess.quarantine.entities.QuarantineLiftRow;
import com.ebenyra.transactions.dataaccess.quarantine.mappers.QuarantineRowMapper;
import com.ebenyra.transactions.domain.core.entities.QuarantineLift;
import com.ebenyra.transactions.domain.service.ports.dataaccess.QuarantineLifts;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** All SQL of the lifts of quarantines. The database proves the basis of a lift again when it is inserted. */
@Repository
public class JdbcQuarantineLifts implements QuarantineLifts {

    private static final String REFUSED = "LIFT_REFUSED: ";

    private final JdbcClient jdbc;

    public JdbcQuarantineLifts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static QuarantineLift map(java.sql.ResultSet row, int n) throws java.sql.SQLException {
        return QuarantineRowMapper.toDomain(new QuarantineLiftRow(
                row.getString("finding_id"),
                row.getObject("lift_incident_id", UUID.class),
                row.getLong("lift_epoch"),
                row.getString("disposition"),
                row.getString("scope"),
                row.getString("lift_request_digest"),
                row.getString("authorization_digest"),
                row.getString("approvals_digest"),
                row.getString("technical_digest"),
                row.getString("financial_digest"),
                row.getString("basis_run_digest"),
                row.getLong("basis_run_sequence"),
                row.getLong("trust_version")));
    }

    @Override
    public Optional<QuarantineLift> find(String findingId) {
        return jdbc.sql("SELECT * FROM quarantine_lift WHERE finding_id = :finding")
                .param("finding", findingId)
                .query(JdbcQuarantineLifts::map)
                .optional();
    }

    @Override
    public Optional<java.time.Instant> recordedAt(String findingId) {
        return jdbc.sql("SELECT recorded_at FROM quarantine_lift WHERE finding_id = :finding")
                .param("finding", findingId)
                .query((row, n) -> row.getTimestamp("recorded_at").toInstant())
                .optional();
    }

    @Override
    public boolean add(QuarantineLift lift) {
        QuarantineLiftRow row = QuarantineRowMapper.toRow(lift);
        int inserted;
        try {
            inserted = jdbc.sql("""
                            INSERT INTO quarantine_lift (finding_id, lift_incident_id, lift_epoch, disposition, scope,
                                lift_request_digest, authorization_digest, approvals_digest, technical_digest,
                                financial_digest, basis_run_digest, basis_run_sequence, trust_version)
                            VALUES (:finding, :incident, :epoch, :disposition, :scope, :request, :authorization,
                                :approvals, :technical, :financial, :basis, :sequence, :trust)
                            ON CONFLICT DO NOTHING""")
                    .param("finding", row.findingId())
                    .param("incident", row.liftIncidentId())
                    .param("epoch", row.liftEpoch())
                    .param("disposition", row.disposition())
                    .param("scope", row.scope())
                    .param("request", row.liftRequestDigest())
                    .param("authorization", row.authorizationDigest())
                    .param("approvals", row.approvalsDigest())
                    .param("technical", row.technicalDigest())
                    .param("financial", row.financialDigest())
                    .param("basis", row.basisRunDigest())
                    .param("sequence", row.basisRunSequence())
                    .param("trust", row.trustVersion())
                    .update();
        } catch (DataAccessException refused) {
            String message = String.valueOf(refused.getMostSpecificCause().getMessage());
            int at = message.indexOf(REFUSED);
            if (at >= 0) {
                throw Problem.conflict(
                        "LIFT_REFUSED",
                        message.substring(at + REFUSED.length())
                                .lines()
                                .findFirst()
                                .orElse(""));
            }
            throw refused;
        }
        if (inserted == 1) {
            return true;
        }
        QuarantineLift kept = find(lift.findingId()).orElseThrow();
        if (!kept.liftRequestDigest().equals(lift.liftRequestDigest())) {
            throw Problem.conflict("LIFT_CONFLICT", "The quarantine was lifted by another request");
        }
        return false;
    }
}
