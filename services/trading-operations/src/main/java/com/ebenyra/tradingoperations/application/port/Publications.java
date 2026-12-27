package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.Instruction;

/** The publication owner. A failure that leaves the outcome unknown is thrown, never reported as a refusal. */
public interface Publications {

    sealed interface Outcome {
        record Published() implements Outcome {}

        record Refused(String code) implements Outcome {}
    }

    /** Asks under a key that is stable for the instruction; the owner answers a key once. */
    Outcome publish(Scope scope, Instruction instruction);

    /** Ends the request of the same key: the answer is what it already did, or a refusal that stays. */
    Outcome withdraw(Scope scope, Instruction instruction);
}
