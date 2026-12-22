package com.ebenyra.archfixtures.violations.configtransaction.config;

import com.ebenyra.common.application.ports.UnitOfWork;

public final class TransactingWiring {

    public void warm(UnitOfWork transaction) {
        transaction.run(() -> {});
    }
}
