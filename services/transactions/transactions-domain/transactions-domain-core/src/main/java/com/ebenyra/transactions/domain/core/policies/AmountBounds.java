package com.ebenyra.transactions.domain.core.policies;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.Money;
import java.util.Map;

/** Mandatory technical bound on any single amount. It is not an approved commercial limit. */
public record AmountBounds(Map<String, String> maximumByCurrency) {

    public AmountBounds {
        maximumByCurrency = Map.copyOf(maximumByCurrency);
    }

    public void check(Money amount) {
        String max = maximumByCurrency.get(amount.currency().code());
        if (max == null) {
            // Describes the deployment, not the intent, so it must not become a lasting verdict.
            throw new Problem(
                    ErrorKind.INVALID, "LIMIT_NOT_CONFIGURED", "No bound is configured for the currency", true);
        }
        if (!amount.isPositive()) {
            throw Problem.invalid("INVALID_AMOUNT", "The amount must be positive");
        }
        if (amount.compareTo(Money.parse(max, amount.currency())) > 0) {
            throw Problem.invalid("AMOUNT_ABOVE_MAXIMUM", "The amount exceeds the configured maximum");
        }
    }
}
