package com.ebenyra.archfixtures.modular.violations.transactionapi.domain.service.handlers;

import org.springframework.transaction.PlatformTransactionManager;

public final class ManagingHandler {

    public Object handle(PlatformTransactionManager manager) {
        return manager.getTransaction(null);
    }
}
