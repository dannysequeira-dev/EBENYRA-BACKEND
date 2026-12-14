package com.ebenyra.archfixtures.modular.violations.servicetrust.domain.service.handlers;

import com.ebenyra.common.recoverytrust.LiftStatements;

public final class TrustingHandler {

    public boolean applied(byte[] statement) {
        return LiftStatements.Applied.isApplied(statement);
    }
}
