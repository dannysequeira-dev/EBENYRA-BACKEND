package com.ebenyra.ledger.dataaccess.journal.entities;

import java.util.UUID;

/** The part of a {@code journal} row that the journal itself carries. */
public record JournalRow(UUID id, UUID operationId, String currency, UUID reversalOf) {}
