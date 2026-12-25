package com.ebenyra.tradingoperations.adapter.out.outbox;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.InstructionFacts;
import com.ebenyra.tradingoperations.domain.Instruction;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Nothing relays these facts yet. */
@Component
public class OutboxInstructionFacts implements InstructionFacts {

    private final OutboxWriter outbox;

    public OutboxInstructionFacts(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    @Override
    public void decided(Scope scope, Instruction instruction) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("instructionId", instruction.id().toString());
        payload.put("type", instruction.type().name());
        payload.put("profileId", instruction.profileId().toString());
        payload.put(
                "marketIds",
                instruction.markets().stream()
                        .map(change -> change.marketId().toString())
                        .toList());
        payload.put("state", instruction.state().name());
        if (instruction.generationId() != null) {
            payload.put("generationId", instruction.generationId().toString());
        } else {
            payload.put("refusalCode", instruction.refusalCode());
        }
        outbox.append(scope, "TradingInstructionDecided", "TradingInstruction", instruction.id(), 1, payload);
    }
}
