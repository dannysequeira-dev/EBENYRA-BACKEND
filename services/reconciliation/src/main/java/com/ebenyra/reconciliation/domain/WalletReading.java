package com.ebenyra.reconciliation.domain;

import com.ebenyra.common.domain.money.CurrencyUnit;

/** The outcome of reading a wallet. */
public sealed interface WalletReading {

    record Stable(WalletSnapshot snapshot) implements WalletReading {}

    /** The pages did not describe one instant, so nothing may be concluded from them. */
    record Torn(CurrencyUnit currency) implements WalletReading {}
}
