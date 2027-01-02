package com.ebenyra.infrastructure.delegatedcontext;

/** Why a context was refused: a code for the log of the owner. The caller learns only that it is not authenticated. */
public final class ContextRefused extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ContextRefused(String reason) {
        super(reason, null, false, false);
    }
}
