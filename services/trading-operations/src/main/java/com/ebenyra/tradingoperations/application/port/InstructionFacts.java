package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.Instruction;

/** The fact of a decided instruction, written in the transaction of the decision. It carries no reason or odds. */
public interface InstructionFacts {

    void decided(Scope scope, Instruction instruction);
}
