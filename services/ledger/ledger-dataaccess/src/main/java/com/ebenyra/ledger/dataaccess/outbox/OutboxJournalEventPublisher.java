package com.ebenyra.ledger.dataaccess.outbox;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.ledger.domain.service.dto.message.JournalMessage;
import com.ebenyra.ledger.domain.service.ports.output.JournalEventPublisher;

/** Writes ledger facts to the versioned outbox envelope of this producer. */
public class OutboxJournalEventPublisher implements JournalEventPublisher {

    private static final String AGGREGATE = "Journal";

    private final OutboxWriter outbox;

    public OutboxJournalEventPublisher(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    @Override
    public void publish(Scope scope, JournalMessage message) {
        outbox.append(
                scope, message.type(), AGGREGATE, message.aggregateId(), message.aggregateVersion(), message.payload());
    }
}
