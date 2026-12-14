package com.ebenyra.ledger.domain.service.dto.response;

import com.ebenyra.ledger.domain.core.valueobjects.Account;
import com.ebenyra.ledger.domain.core.valueobjects.Side;
import java.util.List;
import java.util.UUID;

/** A journal as the callers of the ledger see it. Amounts are decimal strings at currency scale. */
public record JournalView(UUID journalId, UUID operationId, String currency, UUID reversalOf, List<Line> lines) {

    public record Line(Account account, String accountRef, Side side, String amount) {}

    public JournalView {
        lines = List.copyOf(lines);
    }
}
