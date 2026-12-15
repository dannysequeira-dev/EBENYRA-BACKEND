package com.ebenyra.archfixtures.modular.compliant.domain.service.handlers.command;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;

/** Every admitted write, and the read-only entry points, are what a fenced service may use. */
public final class AdmittedContextHandler {

    public long count(UnitOfWork transaction) {
        long before = transaction.snapshot(() -> 0L);
        transaction.admittedRun(AdmissionMode.REGULAR, () -> {});
        return transaction.admittedWith(AdmissionMode.LIFT, context -> before + context.epoch());
    }
}
