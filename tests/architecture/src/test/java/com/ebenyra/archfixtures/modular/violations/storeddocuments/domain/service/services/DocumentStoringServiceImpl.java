package com.ebenyra.archfixtures.modular.violations.storeddocuments.domain.service.services;

import com.ebenyra.common.application.ports.IdempotentCommands;

public final class DocumentStoringServiceImpl {

    private final IdempotentCommands commands;

    public DocumentStoringServiceImpl(IdempotentCommands commands) {
        this.commands = commands;
    }

    public boolean stores() {
        return commands != null;
    }
}
