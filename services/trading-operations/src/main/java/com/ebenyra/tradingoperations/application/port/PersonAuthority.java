package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;

/** Whether a person may still put prices on offer in a book, as the identity owner says without a session. */
public interface PersonAuthority {

    enum Answer {
        AUTHORIZED,
        DENIED,
        UNKNOWN
    }

    /** Never inside a transaction. Without a usable answer it is UNKNOWN. */
    Answer ask(Scope scope, String person);
}
