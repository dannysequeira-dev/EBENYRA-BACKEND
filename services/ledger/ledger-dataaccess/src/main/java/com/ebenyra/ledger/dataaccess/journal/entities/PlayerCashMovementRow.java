package com.ebenyra.ledger.dataaccess.journal.entities;

import java.util.UUID;

/** The player cash lines of one journal, summed by side. */
public record PlayerCashMovementRow(UUID id, UUID operationId, long debitMinor, long creditMinor) {}
