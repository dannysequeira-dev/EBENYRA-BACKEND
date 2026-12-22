package com.ebenyra.ledger.domain.core.entities;

import com.ebenyra.common.domain.money.Money;
import com.ebenyra.ledger.domain.core.valueobjects.Account;
import com.ebenyra.ledger.domain.core.valueobjects.Side;

/** One line of a journal. The reference is empty exactly for an unqualified account. */
public record JournalEntry(Account account, String accountRef, Side side, Money amount) {}
