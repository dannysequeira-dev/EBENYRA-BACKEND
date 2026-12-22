package com.ebenyra.ledger.domain.service.dto.response;

/** The account of a journal line, as the callers of the ledger see it. The names are those of the chart of accounts. */
public enum JournalAccount {
    SYNTHETIC_FUNDING_CLEARING,
    PLAYER_CASH_LIABILITY,
    GAMING_STAKES,
    GAMING_PAYOUTS
}
