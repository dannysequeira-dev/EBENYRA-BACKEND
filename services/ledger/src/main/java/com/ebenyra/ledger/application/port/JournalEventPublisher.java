package com.ebenyra.ledger.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.ledger.domain.Journal;
import com.ebenyra.ledger.domain.JournalEvent;

/** Records a ledger fact in the transaction of the journal it describes. */
public interface JournalEventPublisher {

    void publish(Scope scope, Journal journal, JournalEvent event);
}
