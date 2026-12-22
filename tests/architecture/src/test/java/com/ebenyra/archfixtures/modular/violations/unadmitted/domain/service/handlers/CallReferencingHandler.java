package com.ebenyra.archfixtures.modular.violations.unadmitted.domain.service.handlers;

import com.ebenyra.common.application.ports.UnitOfWork;
import java.util.function.Function;
import java.util.function.Supplier;

public final class CallReferencingHandler {

    public Function<Supplier<String>, String> handle(UnitOfWork transaction) {
        return transaction::call;
    }
}
