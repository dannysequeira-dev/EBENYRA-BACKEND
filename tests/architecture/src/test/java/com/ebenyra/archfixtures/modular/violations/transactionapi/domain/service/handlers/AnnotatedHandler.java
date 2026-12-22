package com.ebenyra.archfixtures.modular.violations.transactionapi.domain.service.handlers;

import org.springframework.transaction.annotation.Transactional;

public final class AnnotatedHandler {

    @Transactional
    public String handle() {
        return "written";
    }
}
