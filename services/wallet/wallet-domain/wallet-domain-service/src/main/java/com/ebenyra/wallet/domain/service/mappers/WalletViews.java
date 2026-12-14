package com.ebenyra.wallet.domain.service.mappers;

import com.ebenyra.wallet.domain.core.entities.Wallet;
import com.ebenyra.wallet.domain.core.valueobjects.OperationEffects;
import com.ebenyra.wallet.domain.service.dto.response.WalletRecoveryEvidence;
import com.ebenyra.wallet.domain.service.dto.response.WalletView;
import java.time.Clock;

/** Builds the authoritative views. */
public final class WalletViews {

    private WalletViews() {}

    public static WalletView of(Wallet wallet, Clock clock) {
        return new WalletView(
                wallet.id(),
                wallet.playerRef(),
                wallet.currency().code(),
                wallet.balance().available().toAmountString(),
                wallet.balance().held().toAmountString(),
                wallet.version(),
                clock.instant());
    }

    public static WalletRecoveryEvidence.Operation operation(OperationEffects effects) {
        return new WalletRecoveryEvidence.Operation(effects.operationId(), effects.intentHash(), effects.effects());
    }
}
