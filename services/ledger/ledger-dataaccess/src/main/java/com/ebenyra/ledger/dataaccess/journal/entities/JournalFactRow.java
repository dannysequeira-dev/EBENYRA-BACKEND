package com.ebenyra.ledger.dataaccess.journal.entities;

import java.util.UUID;

/** The identity columns of a {@code journal} row. */
public record JournalFactRow(UUID id, UUID operationId, String intentHash, UUID reservationId, UUID reversalOf) {}
