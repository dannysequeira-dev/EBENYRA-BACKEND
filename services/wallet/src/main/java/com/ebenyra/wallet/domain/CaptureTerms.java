package com.ebenyra.wallet.domain;

import com.ebenyra.money.Money;
import com.ebenyra.platform.core.Problem;

/**
 * How a hold ends against a confirmed journal: {@code capture} leaves the wallet, {@code release}
 * returns to spendable funds and {@code credit} is added to them.
 */
public record CaptureTerms(Money capture, Money release, Money credit) {

    public CaptureTerms {
        Amounts.requirePositive(capture);
        if (release.isNegative() || credit.isNegative()) {
            throw Problem.invalid("INVALID_AMOUNT", "Amounts must not be negative");
        }
    }
}
