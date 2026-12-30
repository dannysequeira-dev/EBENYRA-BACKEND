package com.ebenyra.tenancypolicy.application;

/** What a command read before its locks changed: the transaction is discarded and the command starts again. */
final class StartOver extends RuntimeException {

    private static final long serialVersionUID = 1L;

    StartOver() {
        super("The command starts over");
    }
}
