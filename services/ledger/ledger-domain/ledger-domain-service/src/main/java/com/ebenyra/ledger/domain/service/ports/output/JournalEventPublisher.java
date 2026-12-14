package com.ebenyra.ledger.domain.service.ports.output;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.ledger.domain.core.entities.Journal;
import com.ebenyra.ledger.domain.core.events.JournalEvent;

/** Records a ledger fact in the transaction of the journal it describes. */
public interface JournalEventPublisher {

    void publish(Scope scope, Journal journal, JournalEvent event);
}
