package com.ebenyra.wallet.domain.core.valueobjects;

import com.ebenyra.common.domain.money.Money;
import java.util.Objects;

/** Spendable and held funds of one wallet. Neither can ever be negative. */
public record Balance(Money available, Money held) {

    public Balance {
        Objects.requireNonNull(available, "available");
        Objects.requireNonNull(held, "held");
        if (available.isNegative() || held.isNegative() || !available.currency().equals(held.currency())) {
            throw new IllegalStateException("A balance is non-negative and holds one currency");
        }
    }

    public boolean covers(Money amount) {
        return available.compareTo(amount) >= 0;
    }

    /** Moves funds from spendable to held. */
    public Balance holding(Money amount) {
        return new Balance(available.minus(amount), held.plus(amount));
    }

    /** Ends a hold: {@code returned} and {@code credited} become spendable. */
    public Balance settling(Money hold, Money returned, Money credited) {
        return new Balance(available.plus(returned).plus(credited), held.minus(hold));
    }

    public Balance crediting(Money amount) {
        return new Balance(available.plus(amount), held);
    }
}
