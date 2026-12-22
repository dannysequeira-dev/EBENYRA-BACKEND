package com.ebenyra.archfixtures.modular.violations.unadmitted.domain.service.handlers;

public final class OverloadingHandler {

    public String handle(OverloadedUnitOfWork transaction) {
        return transaction.admitted(com.ebenyra.common.application.ports.AdmissionMode.REGULAR, () -> "written");
    }
}
