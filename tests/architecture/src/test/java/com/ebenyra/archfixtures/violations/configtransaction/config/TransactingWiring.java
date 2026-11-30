package com.ebenyra.archfixtures.violations.configtransaction.config;

import com.ebenyra.platform.core.UnitOfWork;

public final class TransactingWiring {

    public void warm(UnitOfWork transaction) {
        transaction.run(() -> {});
    }
}
