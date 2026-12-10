package com.ebenyra.transactions.domain;

import com.ebenyra.money.Money;

/** The amounts of one decision on a reservation. */
public record SettlementTerms(Money capture, Money credit, Money loss) {}
