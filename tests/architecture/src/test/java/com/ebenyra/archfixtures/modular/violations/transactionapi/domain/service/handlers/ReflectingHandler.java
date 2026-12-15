package com.ebenyra.archfixtures.modular.violations.transactionapi.domain.service.handlers;

import java.lang.reflect.Method;

public final class ReflectingHandler {

    public String handle(Method method) {
        return method.getName();
    }
}
