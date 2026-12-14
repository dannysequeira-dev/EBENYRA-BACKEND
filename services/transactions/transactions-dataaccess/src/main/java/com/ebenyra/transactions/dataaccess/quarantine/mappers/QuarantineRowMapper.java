package com.ebenyra.transactions.dataaccess.quarantine.mappers;

import com.ebenyra.transactions.dataaccess.quarantine.entities.QuarantineLiftRow;
import com.ebenyra.transactions.dataaccess.quarantine.entities.QuarantineRow;
import com.ebenyra.transactions.domain.core.entities.Quarantine;
import com.ebenyra.transactions.domain.core.entities.QuarantineLift;

/** Rows to domain types and back. Enum constants are stored by their names. */
public final class QuarantineRowMapper {

    private QuarantineRowMapper() {}

    public static Quarantine toDomain(QuarantineRow row) {
        return new Quarantine(
                row.findingId(),
                row.incidentId(),
                row.epoch(),
                Quarantine.Category.valueOf(row.category()),
                row.subject(),
                row.expectedOperation(),
                row.intentHash());
    }

    public static QuarantineRow toRow(Quarantine quarantine) {
        return new QuarantineRow(
                quarantine.findingId(),
                quarantine.incidentId(),
                quarantine.epoch(),
                quarantine.category().name(),
                quarantine.subject(),
                quarantine.expectedOperation(),
                quarantine.intentHash());
    }

    public static QuarantineLift toDomain(QuarantineLiftRow row) {
        return new QuarantineLift(
                row.findingId(),
                row.liftIncidentId(),
                row.liftEpoch(),
                row.disposition(),
                row.scope(),
                row.liftRequestDigest(),
                row.authorizationDigest(),
                row.approvalsDigest(),
                row.technicalDigest(),
                row.financialDigest(),
                row.basisRunDigest(),
                row.basisRunSequence(),
                row.trustVersion());
    }

    public static QuarantineLiftRow toRow(QuarantineLift lift) {
        return new QuarantineLiftRow(
                lift.findingId(),
                lift.liftIncidentId(),
                lift.liftEpoch(),
                lift.disposition(),
                lift.scope(),
                lift.liftRequestDigest(),
                lift.authorizationDigest(),
                lift.approvalsDigest(),
                lift.technicalDigest(),
                lift.financialDigest(),
                lift.basisRunDigest(),
                lift.basisRunSequence(),
                lift.trustVersion());
    }
}
