package com.ebenyra.wallet.domain.core.policies;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.Money;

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
