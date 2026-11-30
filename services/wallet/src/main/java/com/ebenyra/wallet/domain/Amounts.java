package com.ebenyra.wallet.domain;

import com.ebenyra.money.Money;
import com.ebenyra.platform.core.Problem;

/** Rules about amounts that a command names. */
public final class Amounts {

    private Amounts() {}

    public static Money requirePositive(Money amount) {
        if (!amount.isPositive()) {
            throw Problem.invalid("INVALID_AMOUNT", "The amount must be positive");
        }
        return amount;
    }
}
