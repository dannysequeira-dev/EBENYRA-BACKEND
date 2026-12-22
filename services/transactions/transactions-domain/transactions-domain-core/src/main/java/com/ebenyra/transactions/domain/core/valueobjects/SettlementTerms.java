package com.ebenyra.transactions.domain.core.valueobjects;

import com.ebenyra.common.domain.money.Money;

/** The amounts of one decision on a reservation. */
public record SettlementTerms(Money capture, Money credit, Money loss) {}
