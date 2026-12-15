package com.ebenyra.ledger.domain.service.dto.response;

import java.util.List;
import java.util.UUID;

/** A journal as the callers of the ledger see it. Amounts are decimal strings at currency scale. */
public record JournalView(UUID journalId, UUID operationId, String currency, UUID reversalOf, List<Line> lines) {

    public record Line(JournalAccount account, String accountRef, JournalSide side, String amount) {}

    public JournalView {
        lines = List.copyOf(lines);
    }
}
