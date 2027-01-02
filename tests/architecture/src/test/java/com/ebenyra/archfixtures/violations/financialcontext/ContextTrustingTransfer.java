package com.ebenyra.archfixtures.violations.financialcontext;

import com.ebenyra.infrastructure.delegatedcontext.ContextVerifier;

/** A movement of money that would accept what a person's context says. */
public class ContextTrustingTransfer {

    private final ContextVerifier verifier;

    public ContextTrustingTransfer(ContextVerifier verifier) {
        this.verifier = verifier;
    }

    public Object accept(String context) {
        return verifier.verify(context, "api-gateway", null);
    }
}
