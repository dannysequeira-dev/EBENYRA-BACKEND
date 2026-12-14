package com.ebenyra.transactions.domain;

import com.ebenyra.common.domain.money.Money;

/** One journal line that a saga asks the Ledger to post. */
public record PostingLine(String account, String accountRef, String side, Money amount) {}
