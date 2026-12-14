package com.ebenyra.ledger.domain;

import com.ebenyra.common.domain.money.Money;

/** One line of a journal. The reference is empty exactly for an unqualified account. */
public record JournalEntry(Account account, String accountRef, Side side, Money amount) {}
