package com.ebenyra.archfixtures.violations.domainport.domain;

import com.ebenyra.platform.core.UnitOfWork;

public final class TransactionalRule {

    public boolean allows(UnitOfWork transaction) {
        return transaction != null;
    }
}
