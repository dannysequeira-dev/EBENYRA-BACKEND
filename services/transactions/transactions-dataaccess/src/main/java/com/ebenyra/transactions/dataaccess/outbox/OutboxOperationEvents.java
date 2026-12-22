package com.ebenyra.transactions.dataaccess.outbox;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.service.dto.message.OperationMessage;
import com.ebenyra.transactions.domain.service.ports.output.OperationEvents;

/** Writes saga facts to the versioned outbox envelope of this producer. */
public class OutboxOperationEvents implements OperationEvents {

    private static final String AGGREGATE = "MoneyOperation";

    private final OutboxWriter outbox;

    public OutboxOperationEvents(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    @Override
    public void publish(Scope scope, OperationMessage message) {
        outbox.append(
                scope, message.type(), AGGREGATE, message.aggregateId(), message.aggregateVersion(), message.payload());
    }
}
