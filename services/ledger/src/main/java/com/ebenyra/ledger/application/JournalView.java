package com.ebenyra.ledger.application;

import com.ebenyra.ledger.domain.Account;
import com.ebenyra.ledger.domain.Journal;
import com.ebenyra.ledger.domain.Side;
import java.util.List;
import java.util.UUID;

/** A journal as the callers of the ledger see it. Amounts are decimal strings at currency scale. */
public record JournalView(UUID journalId, UUID operationId, String currency, UUID reversalOf, List<Line> lines) {

    public record Line(Account account, String accountRef, Side side, String amount) {}

    public JournalView {
        lines = List.copyOf(lines);
    }

    static JournalView of(Journal journal) {
        return new JournalView(
                journal.id(),
                journal.operationId(),
                journal.currency().code(),
                journal.reversalOf(),
                journal.entries().stream()
                        .map(entry -> new Line(
                                entry.account(),
                                entry.accountRef(),
                                entry.side(),
                                entry.amount().toAmountString()))
                        .toList());
    }
}
