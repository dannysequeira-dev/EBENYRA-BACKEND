package com.ebenyra.wallet.application;

import com.ebenyra.wallet.domain.Wallet;
import java.time.Clock;

/** Builds the authoritative view. */
final class WalletViews {

    private WalletViews() {}

    static WalletView of(Wallet wallet, Clock clock) {
        return new WalletView(
                wallet.id(),
                wallet.playerRef(),
                wallet.currency().code(),
                wallet.balance().available().toAmountString(),
                wallet.balance().held().toAmountString(),
                wallet.version(),
                clock.instant());
    }
}
