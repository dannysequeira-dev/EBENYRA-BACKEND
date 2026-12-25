package com.ebenyra.tradingoperations.adapter.in.web;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.tradingoperations.application.InstructionService;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MarketChange;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Internal trading API. The actor is the authenticated caller; a request cannot name one. */
@RestController
@RequestMapping("/internal/v1/trading")
public class TradingController {

    private final InstructionService instructions;

    public TradingController(InstructionService instructions) {
        this.instructions = instructions;
    }

    public record InstructionRequest(
            UUID tenantId,
            UUID bookId,
            UUID profileId,
            String idempotencyKey,
            String reason,
            Instruction.Type type,
            Long policyVersion,
            List<MarketChange> markets) {
        public InstructionRequest {
            markets = markets == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(markets));
        }

        @Override
        public List<MarketChange> markets() {
            return Collections.unmodifiableList(markets);
        }
    }

    @PostMapping("/instructions")
    public Instruction instruct(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody InstructionRequest request) {
        caller.require("trading:instruct");
        Scope scope = caller.scope(request.tenantId(), request.bookId());
        return instructions.instruct(new InstructionService.Command(
                scope,
                caller.name(),
                request.idempotencyKey(),
                request.reason(),
                request.profileId(),
                request.type(),
                request.policyVersion(),
                request.markets()));
    }

    @GetMapping("/instructions/{id}")
    public Instruction get(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID id,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require("trading:read");
        return instructions.get(caller.scope(tenantId, bookId), id);
    }

    @GetMapping("/history")
    public InstructionService.History history(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam UUID marketId,
            @RequestParam(required = false) UUID after,
            @RequestParam(defaultValue = "50") int limit) {
        caller.require("trading:read");
        return instructions.history(caller.scope(tenantId, bookId), marketId, after, limit);
    }
}
