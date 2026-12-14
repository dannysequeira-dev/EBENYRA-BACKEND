package com.ebenyra.archfixtures.modular.violations.coreport.domain.core.policies;

import com.ebenyra.common.application.ports.UnitOfWork;

public final class TransactionalPolicy {

    public void decide(UnitOfWork unitOfWork) {
        unitOfWork.run(() -> {});
    }
}
