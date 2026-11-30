package com.ebenyra.reconciliation.application.port;

import com.ebenyra.platform.core.Scope;
import com.ebenyra.reconciliation.domain.WalletReading;
import java.util.List;
import java.util.UUID;

/** Reads the Wallet. Missing evidence is a failure, never an answer. */
public interface WalletSource {

    List<UUID> walletIds(Scope scope);

    WalletReading read(Scope scope, UUID walletId);

    long version(Scope scope, UUID walletId);
}
