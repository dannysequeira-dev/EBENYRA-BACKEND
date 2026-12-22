package com.ebenyra.archfixtures.violations.schedulingtrust.adapter.in.scheduling;

import com.ebenyra.common.recoverytrust.CanonicalStatement;

public final class StatementWorker {

    public byte[] tick(CanonicalStatement statement) {
        return statement.bytes();
    }
}
