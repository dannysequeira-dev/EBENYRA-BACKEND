package com.ebenyra.reconciliation.application.port;

import com.ebenyra.platform.core.Scope;
import java.util.UUID;

/** The only command reconciliation can send. It stops new holds and changes no balance. */
public interface WalletFreeze {

    void freeze(Scope scope, UUID walletId, String reason);
}
