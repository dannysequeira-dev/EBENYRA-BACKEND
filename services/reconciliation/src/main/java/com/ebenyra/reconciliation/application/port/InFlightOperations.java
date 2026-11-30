package com.ebenyra.reconciliation.application.port;

import com.ebenyra.platform.core.Scope;
import java.util.Set;
import java.util.UUID;

/** The money operations of a wallet that have not ended. */
public interface InFlightOperations {

    Set<UUID> pending(Scope scope, UUID walletId);
}
