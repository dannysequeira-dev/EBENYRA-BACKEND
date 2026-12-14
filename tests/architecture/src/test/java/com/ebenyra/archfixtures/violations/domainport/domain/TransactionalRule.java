package com.ebenyra.archfixtures.violations.domainport.domain;

import com.ebenyra.common.application.ports.UnitOfWork;

public final class TransactionalRule {

    public boolean allows(UnitOfWork transaction) {
        return transaction != null;
    }
}
