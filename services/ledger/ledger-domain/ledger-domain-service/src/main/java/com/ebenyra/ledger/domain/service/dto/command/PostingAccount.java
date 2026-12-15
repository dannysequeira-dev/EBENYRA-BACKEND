package com.ebenyra.ledger.domain.service.dto.command;

/** The account of a requested posting line, as a caller states it. The names are those of the chart of accounts. */
public enum PostingAccount {
    SYNTHETIC_FUNDING_CLEARING,
    PLAYER_CASH_LIABILITY,
    GAMING_STAKES,
    GAMING_PAYOUTS
}
