package com.ebenyra.ledger.domain.service.dto.response;

import java.util.List;
import java.util.UUID;

/** {@code nextAfter} is absent on the last page. */
public record WalletJournals(List<WalletJournal> journals, UUID nextAfter) {

    public WalletJournals {
        journals = List.copyOf(journals);
    }
}
