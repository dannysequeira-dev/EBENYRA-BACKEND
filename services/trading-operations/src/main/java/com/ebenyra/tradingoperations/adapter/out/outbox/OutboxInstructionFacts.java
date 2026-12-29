package com.ebenyra.tradingoperations.adapter.out.outbox;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.InstructionFacts;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MainLine;
import com.ebenyra.tradingoperations.domain.Suspension;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Only suspension changes are sent on, to the publication service. */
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

    @Override
    public void settled(Scope scope, Instruction instruction) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("instructionId", instruction.id().toString());
        payload.put("state", instruction.state().name());
        payload.put("eventId", instruction.publication().eventId().toString());
        payload.put("generationId", instruction.generationId().toString());
        if (instruction.refusalCode() != null) {
            payload.put("refusalCode", instruction.refusalCode());
        }
        outbox.append(scope, "TradingInstructionSettled", "TradingInstruction", instruction.id(), 2, payload);
    }

    @Override
    public void mainLineMoved(Scope scope, MainLine mainLine) {
        outbox.append(
                scope,
                "MainLineChanged",
                "TradingMainLine",
                DerivedId.of(
                        "trading-main-line",
                        scope.tenantId(),
                        scope.bookId(),
                        mainLine.profileId(),
                        mainLine.eventId(),
                        mainLine.familyId()),
                mainLine.revision(),
                Map.of(
                        "profileId", mainLine.profileId().toString(),
                        "eventId", mainLine.eventId().toString(),
                        "familyId", mainLine.familyId(),
                        "marketId", mainLine.marketId().toString(),
                        "instructionId", mainLine.instructionId().toString(),
                        "revision", mainLine.revision()));
    }

    @Override
    public void suspensionChanged(Scope scope, Suspension suspension, String actor, String reason) {
        outbox.append(
                scope,
                "TradingSuspensionChanged",
                "TradingSuspension",
                DerivedId.of(
                        "trading-suspension",
                        scope.tenantId(),
                        scope.bookId(),
                        suspension.profileId(),
                        suspension.marketId()),
                suspension.version(),
                Map.of(
                        "profileId", suspension.profileId().toString(),
                        "marketId", suspension.marketId().toString(),
                        "suspended", suspension.suspended(),
                        "version", suspension.version(),
                        "actor", actor,
                        "reason", reason));
    }
}
