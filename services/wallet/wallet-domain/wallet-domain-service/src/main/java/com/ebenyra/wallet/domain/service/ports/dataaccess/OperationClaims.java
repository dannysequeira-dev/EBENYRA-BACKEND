package com.ebenyra.wallet.domain.service.ports.dataaccess;

import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.UUID;

/** The claims of money operations on this Wallet. */
public interface OperationClaims {

    /**
     * Records the fingerprint for the operation unless it already has one, in the current
     * transaction. A concurrent first claim is waited for.
     *
     * @return the fingerprint that the operation has now
     */
    String claim(Scope scope, UUID operationId, String intentHash);
}
