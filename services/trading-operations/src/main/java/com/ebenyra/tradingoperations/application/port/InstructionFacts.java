package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MainLine;
import com.ebenyra.tradingoperations.domain.Suspension;

/** The fact of a decided instruction, written in the transaction of the decision. It carries no reason or odds. */
public interface InstructionFacts {

    void decided(Scope scope, Instruction instruction);

    /** The fact of a published or failed instruction, written in the transaction of the outcome. */
    void settled(Scope scope, Instruction instruction);

    /** The fact of a main line that moved, written in the transaction of the move. */
    void mainLineMoved(Scope scope, MainLine mainLine);

    /** The hold as it now is, with who changed it and why; repeated to the publication service. */
    void suspensionChanged(Scope scope, Suspension suspension, String actor, String reason);
}
