package com.ebenyra.transactions.dataaccess.restore.entities;

import java.util.UUID;

/** A {@code recovery_escalation} row. */
public record EscalationRow(
        String id, UUID incidentId, long epoch, String owner, UUID operationId, String step, String reason) {}
