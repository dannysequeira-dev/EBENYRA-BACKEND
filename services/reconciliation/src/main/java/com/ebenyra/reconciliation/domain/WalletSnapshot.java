package com.ebenyra.reconciliation.domain;

import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.money.Money;
import java.util.List;

/** A wallet as it stood at one version, with its permanent movements. */
public record WalletSnapshot(
        CurrencyUnit currency, Money available, Money held, long version, List<Evaluator.Movement> movements) {

    public WalletSnapshot {
        movements = List.copyOf(movements);
    }
}
