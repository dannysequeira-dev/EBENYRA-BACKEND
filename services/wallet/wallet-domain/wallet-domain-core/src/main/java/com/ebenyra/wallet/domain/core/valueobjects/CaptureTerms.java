package com.ebenyra.wallet.domain.core.valueobjects;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.wallet.domain.core.policies.Amounts;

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
