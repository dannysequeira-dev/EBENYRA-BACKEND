package com.ebenyra.archfixtures.violations.nestedport.domain;

import com.ebenyra.common.application.ports.UnitOfWork;

public final class NestedPortRule {

    public void abandon(UnitOfWork.Transaction transaction) {
        transaction.rollbackOnly();
    }
}
