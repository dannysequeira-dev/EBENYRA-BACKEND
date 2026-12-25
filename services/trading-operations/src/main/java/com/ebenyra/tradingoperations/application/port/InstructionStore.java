package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.Instruction;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface InstructionStore {

    /** False when the key is taken already. */
    boolean insert(Scope scope, Instruction instruction);

    Optional<Instruction> byKey(Scope scope, String idempotencyKey);

    Optional<Instruction> byId(Scope scope, UUID id);

    /** Writes the decision of an instruction that is still RECEIVED; false when another one was first. */
    boolean decide(Scope scope, Instruction instruction, String actor);

    /** Instructions that name the market, oldest first, after the given one. */
    List<Instruction> history(Scope scope, UUID marketId, UUID after, int limit);
}
