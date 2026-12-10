package com.ebenyra.transactions.config;

import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.money.Money;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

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
}
