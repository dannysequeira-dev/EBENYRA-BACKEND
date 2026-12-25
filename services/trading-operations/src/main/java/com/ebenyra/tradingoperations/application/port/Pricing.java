package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.Priced;
import java.util.List;
import java.util.UUID;

/** The pricing owner. A failure that leaves the outcome unknown is thrown, never reported as a refusal. */
public interface Pricing {

    sealed interface Outcome {
        record Calculated(UUID generationId, List<Priced> prices) implements Outcome {
            public Calculated {
                prices = List.copyOf(prices);
            }
        }

        record Refused(String code) implements Outcome {}
    }

    /** Asks under a key that is stable for the instruction, so that asking again cannot calculate twice. */
    Outcome calculate(Scope scope, Instruction instruction);
}
