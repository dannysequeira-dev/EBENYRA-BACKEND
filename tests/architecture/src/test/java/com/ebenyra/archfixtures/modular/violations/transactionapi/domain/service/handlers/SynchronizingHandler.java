package com.ebenyra.archfixtures.modular.violations.transactionapi.domain.service.handlers;

import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Only the read of isActualTransactionActive is allowed on the manager; anything else shapes the transaction. */
public final class SynchronizingHandler {

    public boolean handle() {
        return TransactionSynchronizationManager.isSynchronizationActive();
    }
}
