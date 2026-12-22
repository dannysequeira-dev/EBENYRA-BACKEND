package com.ebenyra.transactions.dataaccess.quarantine.entities;

import java.util.UUID;

/** A {@code recovery_quarantine} row. */
public record QuarantineRow(
        String findingId,
        UUID incidentId,
        long epoch,
        String category,
        UUID subject,
        UUID expectedOperation,
        String intentHash) {}
