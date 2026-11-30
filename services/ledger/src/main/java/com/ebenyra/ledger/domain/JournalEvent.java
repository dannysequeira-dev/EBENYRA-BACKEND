package com.ebenyra.ledger.domain;

import java.util.UUID;

/** The facts of the ledger. */
public sealed interface JournalEvent {

    record Posted(UUID operationId) implements JournalEvent {}

    record Reversed(UUID operationId) implements JournalEvent {}
}
