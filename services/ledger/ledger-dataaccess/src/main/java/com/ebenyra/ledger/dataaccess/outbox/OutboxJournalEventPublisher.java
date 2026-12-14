package com.ebenyra.ledger.dataaccess.outbox;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.ledger.domain.core.entities.Journal;
import com.ebenyra.ledger.domain.core.events.JournalEvent;
import com.ebenyra.ledger.domain.service.ports.output.JournalEventPublisher;
import java.util.Map;

/** Translates ledger events to the versioned outbox contract of this producer. */
public class OutboxJournalEventPublisher implements JournalEventPublisher {

    private final OutboxWriter outbox;

    public OutboxJournalEventPublisher(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    @Override
    public void publish(Scope scope, Journal journal, JournalEvent event) {
        String type = switch (event) {
            case JournalEvent.Posted posted -> "JournalPosted";
            case JournalEvent.Reversed reversed -> "JournalReversed";
        };
        // A journal never changes, so it only ever has version 1.
        outbox.append(
                scope,
                type,
                "Journal",
                journal.id(),
                1L,
                Map.of(
                        "operationId",
                        journal.operationId().toString(),
                        "currency",
                        journal.currency().code()));
    }
}
