package com.ebenyra.ledger.dataaccess.journal.entities;

/** A {@code journal_line} row. */
public record JournalLineRow(String account, String accountRef, String side, long amountMinor) {}
