package com.ebenyra.reconciliation.domain;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import java.util.List;

/** A wallet as it stood at one version, with its permanent movements. */
public record WalletSnapshot(
        CurrencyUnit currency, Money available, Money held, long version, List<Evaluator.Movement> movements) {

    public WalletSnapshot {
        movements = List.copyOf(movements);
    }
}
