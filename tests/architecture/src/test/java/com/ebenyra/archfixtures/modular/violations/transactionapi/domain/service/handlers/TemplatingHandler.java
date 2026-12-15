package com.ebenyra.archfixtures.modular.violations.transactionapi.domain.service.handlers;

import org.springframework.transaction.support.TransactionTemplate;

public final class TemplatingHandler {

    public String handle(TransactionTemplate template) {
        return template.execute(status -> "written");
    }
}
