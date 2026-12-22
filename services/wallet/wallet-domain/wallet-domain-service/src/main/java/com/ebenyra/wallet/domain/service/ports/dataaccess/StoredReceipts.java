package com.ebenyra.wallet.domain.service.ports.dataaccess;

import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.Optional;
import java.util.UUID;

/** The receipts of effect commands as this Wallet recorded them (ADR-024). */
public interface StoredReceipts {

    /**
     * A recorded receipt: the fields of the stored document, then its identity.
     *
     * @param operationId absent for a receipt older than receipt identities
     * @param intentHash absent for a receipt older than receipt identities
     */
    record Stored(
            String status,
            String reason,
            UUID walletId,
            UUID movementId,
            String available,
            String held,
            String currency,
            long walletVersion,
            UUID operationId,
            String intentHash) {}

    /** The recorded receipt of a command key; empty when none was recorded. Reads only. */
    Optional<Stored> find(Scope scope, String commandKey);

    /**
     * States the operation and the intent of the receipt that the current transaction is creating. It
     * must run before the response is stored.
     */
    void identify(Scope scope, String commandKey, UUID operationId, String intentHash);
}
