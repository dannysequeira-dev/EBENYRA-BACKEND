package com.ebenyra.tradingoperations.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.delegatedcontext.Originator;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.tradingoperations.application.InstructionService;
import com.ebenyra.tradingoperations.application.SuspensionService;
import com.ebenyra.tradingoperations.domain.HistoryQuery;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MarketChange;
import com.ebenyra.tradingoperations.domain.Suspension;
import java.time.Instant;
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
    private final SuspensionService suspensions;

    public TradingController(InstructionService instructions, SuspensionService suspensions) {
        this.instructions = instructions;
        this.suspensions = suspensions;
    }

    public record InstructionRequest(
            UUID tenantId,
            UUID bookId,
            UUID profileId,
            String idempotencyKey,
            String reason,
            Instruction.Type type,
            Long policyVersion,
            List<MarketChange> markets,
            UUID eventId,
            Long expectedBoardRevision,
            List<UUID> withdrawnMarketIds,
            MainLineMove mainLine) {
        public InstructionRequest {
            withdrawnMarketIds = withdrawnMarketIds == null
                    ? List.of()
                    : Collections.unmodifiableList(new ArrayList<>(withdrawnMarketIds));
            markets = markets == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(markets));
        }

        @Override
        public List<MarketChange> markets() {
            return Collections.unmodifiableList(markets);
        }

        @Override
        public List<UUID> withdrawnMarketIds() {
            return Collections.unmodifiableList(withdrawnMarketIds);
        }
    }

    public record MainLineMove(UUID fromMarketId, UUID toMarketId, Long expectedRevision) {}

    public record SuspensionRequest(
            UUID tenantId,
            UUID bookId,
            UUID profileId,
            UUID marketId,
            Boolean suspended,
            Long expectedVersion,
            String reason) {}

    /** The hold as it is, so that a trader knows which version to change. Version 0 when there was never one. */
    @GetMapping("/suspensions")
    public Suspension suspension(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam UUID profileId,
            @RequestParam UUID marketId) {
        caller.require("trading:read");
        return suspensions.current(caller.scope(tenantId, bookId), profileId, marketId);
    }

    @PostMapping("/suspensions")
    public Suspension suspend(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = Originator.ATTRIBUTE, required = false) Originator originator,
            @RequestBody SuspensionRequest request) {
        if (Boolean.TRUE.equals(request.suspended())) {
            Directions.requireProtect(caller);
        } else {
            caller.require("trading:instruct");
        }
        Scope scope = caller.scope(request.tenantId(), request.bookId());
        if (request.suspended() == null || request.expectedVersion() == null) {
            throw Problem.invalid("INVALID_REQUEST", "The state and the expected version are required");
        }
        return suspensions.change(new SuspensionService.Command(
                scope,
                caller.name(),
                request.profileId(),
                request.marketId(),
                request.suspended(),
                request.expectedVersion(),
                request.reason(),
                Directions.by(originator)));
    }

    @PostMapping("/instructions")
    public Instruction instruct(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = Originator.ATTRIBUTE, required = false) Originator originator,
            @RequestBody InstructionRequest request) {
        caller.require("trading:instruct");
        Scope scope = caller.scope(request.tenantId(), request.bookId());
        // Putting prices on offer is granted apart from calculating them.
        if (publication(request) != null) {
            caller.require("trading:publish");
        }
        return instructions.instruct(new InstructionService.Command(
                scope,
                caller.name(),
                request.idempotencyKey(),
                request.reason(),
                request.profileId(),
                request.type(),
                request.policyVersion(),
                request.markets(),
                publication(request),
                Directions.by(originator)));
    }

    /** Publishing is asked for by naming the event and the board revision; neither alone is meaningful. */
    private static Instruction.Publication publication(InstructionRequest request) {
        if (request.mainLine() == null
                && request.eventId() == null
                && request.expectedBoardRevision() == null
                && request.withdrawnMarketIds().isEmpty()) {
            return null;
        }
        if (request.eventId() == null
                || request.expectedBoardRevision() == null
                || request.withdrawnMarketIds().stream().anyMatch(java.util.Objects::isNull)) {
            throw Problem.invalid("INVALID_REQUEST", "A publication names the event and the board revision seen");
        }
        var move = request.mainLine();
        return new Instruction.Publication(
                request.eventId(),
                request.expectedBoardRevision(),
                request.withdrawnMarketIds(),
                move == null
                        ? null
                        : new Instruction.Move(move.fromMarketId(), move.toMarketId(), move.expectedRevision(), null));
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

    @GetMapping("/main-lines")
    public InstructionService.MainLines mainLines(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam UUID profileId,
            @RequestParam UUID eventId) {
        caller.require("trading:read");
        return instructions.mainLines(caller.scope(tenantId, bookId), profileId, eventId);
    }

    @GetMapping("/ticker-feed")
    public InstructionService.Feed feed(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam java.time.Instant since,
            @RequestParam(defaultValue = "0") long after,
            @RequestParam(defaultValue = "200") int limit) {
        caller.require("trading:read");
        return instructions.feed(caller.scope(tenantId, bookId), since, after, limit);
    }

    @GetMapping("/history")
    public InstructionService.History history(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) UUID marketId,
            @RequestParam(required = false) UUID eventId,
            @RequestParam(required = false) UUID profileId,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant until,
            @RequestParam(required = false) UUID after,
            @RequestParam(defaultValue = "50") int limit) {
        caller.require("trading:read");
        return instructions.history(
                caller.scope(tenantId, bookId),
                new HistoryQuery(marketId, eventId, profileId, source, from, until, after),
                limit);
    }
}
