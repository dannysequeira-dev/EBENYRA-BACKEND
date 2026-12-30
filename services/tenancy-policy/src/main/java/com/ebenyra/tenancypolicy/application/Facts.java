package com.ebenyra.tenancypolicy.application;

import com.ebenyra.tenancypolicy.application.port.Journal;
import java.util.UUID;

/** A fact of a change: identifiers and codes only, never free text. */
public class Facts {

    private final Journal journal;

    public Facts(Journal journal) {
        this.journal = journal;
    }

    void record(Command command, String type, String aggregate, UUID id, long version, UUID tenantId, Object... pairs) {
        journal.fact(
                new Journal.Fact(type, aggregate, id, version, tenantId, Answer.map(pairs)),
                command.actor().name(),
                command.idempotencyKey());
    }
}
