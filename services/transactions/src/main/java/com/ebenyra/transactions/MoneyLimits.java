package com.ebenyra.transactions;

import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.money.Money;
import com.ebenyra.platform.ApiException;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.http.HttpStatus;

/** Mandatory technical bound on any single amount. It is not an approved commercial limit. */
@ConfigurationProperties("ebenyra.money")
public record MoneyLimits(Map<String, String> maxOperationAmount) {

    public MoneyLimits {
        if (maxOperationAmount == null || maxOperationAmount.isEmpty()) {
            throw new IllegalStateException("ebenyra.money.max-operation-amount is required");
        }
        maxOperationAmount.forEach((code, amount) -> {
            if (!Money.parse(amount, CurrencyUnit.of(code)).isPositive()) {
                throw new IllegalStateException("The maximum amount must be positive");
            }
        });
        maxOperationAmount = Map.copyOf(maxOperationAmount);
    }

    public void check(Money amount) {
        String max = maxOperationAmount.get(amount.currency().code());
        if (max == null) {
            // Describes the deployment, not the intent, so it must not become a lasting verdict.
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "LIMIT_NOT_CONFIGURED", "No bound is configured for the currency", true);
        }
        if (!amount.isPositive()) {
            throw ApiException.invalid("INVALID_AMOUNT", "The amount must be positive");
        }
        if (amount.compareTo(Money.parse(max, amount.currency())) > 0) {
            throw ApiException.invalid("AMOUNT_ABOVE_MAXIMUM", "The amount exceeds the configured maximum");
        }
    }
}
