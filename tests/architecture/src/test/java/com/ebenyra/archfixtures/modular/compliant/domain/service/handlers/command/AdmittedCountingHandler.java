package com.ebenyra.archfixtures.modular.compliant.domain.service.handlers.command;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;

public final class AdmittedCountingHandler {

    public long count(UnitOfWork transaction) {
        long before = transaction.readOnly(() -> 0L);
        return transaction.admittedCall(AdmissionMode.REGULAR, () -> before + 1);
    }
}
