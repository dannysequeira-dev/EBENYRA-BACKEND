package com.ebenyra.ledger;

import java.util.List;
import java.util.UUID;

public record JournalView(UUID journalId, UUID operationId, String currency, UUID reversalOf, List<Line> lines) {

    public JournalView {
        lines = List.copyOf(lines);
    }
}
