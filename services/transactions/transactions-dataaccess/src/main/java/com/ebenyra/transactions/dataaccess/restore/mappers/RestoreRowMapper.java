package com.ebenyra.transactions.dataaccess.restore.mappers;

import com.ebenyra.transactions.dataaccess.restore.entities.EscalationRow;
import com.ebenyra.transactions.domain.core.entities.Escalation;

/** Rows to domain types and back. */
public final class RestoreRowMapper {

    private RestoreRowMapper() {}

    public static Escalation toDomain(EscalationRow row) {
        return new Escalation(
                row.id(), row.incidentId(), row.epoch(), row.owner(), row.operationId(), row.step(), row.reason());
    }

    public static EscalationRow toRow(Escalation escalation) {
        return new EscalationRow(
                escalation.id(),
                escalation.incidentId(),
                escalation.epoch(),
                escalation.owner(),
                escalation.operationId(),
                escalation.step(),
                escalation.reason());
    }
}
