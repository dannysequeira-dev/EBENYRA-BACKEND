package com.ebenyra.archfixtures.modular.violations.unadmitted.domain.service.handlers;

import com.ebenyra.common.application.ports.UnitOfWork;

public final class RequiringHandler {

    public Object handle(UnitOfWork transaction) {
        return transaction.required(open -> "written");
    }
}
