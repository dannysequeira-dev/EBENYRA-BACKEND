package com.ebenyra.ledger.domain.service.mappers;

import com.ebenyra.ledger.domain.core.entities.Journal;
import com.ebenyra.ledger.domain.core.events.JournalEvent;
import com.ebenyra.ledger.domain.service.dto.message.JournalMessage;
import java.util.Map;

/** A ledger fact, as the versioned contract of this producer states it. */
public final class JournalMessages {

    private JournalMessages() {}

    public static JournalMessage of(Journal journal, JournalEvent event) {
        String type = switch (event) {
            case JournalEvent.Posted posted -> "JournalPosted";
            case JournalEvent.Reversed reversed -> "JournalReversed";
        };
        // A journal never changes, so it only ever has version 1.
        return new JournalMessage(
                type,
                journal.id(),
                1L,
                Map.of(
                        "operationId",
                        journal.operationId().toString(),
                        "currency",
                        journal.currency().code()));
    }
}
