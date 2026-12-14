package com.ebenyra.reconciliation.application.port;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.reconciliation.domain.WalletHolds;
import com.ebenyra.reconciliation.domain.WalletReading;
import java.util.List;
import java.util.UUID;

/** Reads the Wallet. Missing evidence is a failure, never an answer. */
public interface WalletSource {

    List<UUID> walletIds(Scope scope);

    WalletReading read(Scope scope, UUID walletId);

    long version(Scope scope, UUID walletId);

    WalletHolds holds(Scope scope, UUID walletId, CurrencyUnit currency);
}
