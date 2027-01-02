package com.ebenyra.marketpublication.adapter.in.web;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.delegatedcontext.Originator;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.marketpublication.application.OfferService;
import com.ebenyra.marketpublication.application.PublicationService;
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

/** Internal publication API of a book. */
@RestController
@RequestMapping("/internal/v1")
public class OfferController {

    private final PublicationService publications;
    private final OfferService offers;

    public OfferController(PublicationService publications, OfferService offers) {
        this.publications = publications;
        this.offers = offers;
    }

    public record OfferRequest(
            UUID tenantId,
            UUID bookId,
            UUID profileId,
            OfferService.Action action,
            Long expectedRevision,
            String idempotencyKey,
            String reason) {}

    @PostMapping("/offers/{marketId}")
    public OfferService.Receipt control(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = Originator.ATTRIBUTE, required = false) Originator originator,
            @PathVariable UUID marketId,
            @RequestBody OfferRequest request) {
        if (request.action() == OfferService.Action.SUSPEND) {
            Directions.requireWithdraw(caller);
        } else {
            caller.require("board:write");
        }
        return offers.control(new OfferService.Command(
                caller.scope(request.tenantId(), request.bookId()),
                request.profileId(),
                marketId,
                request.action(),
                request.expectedRevision(),
                caller.name(),
                request.idempotencyKey(),
                request.reason(),
                Directions.by(originator)));
    }

    public record PublicationRequest(
            UUID tenantId,
            UUID bookId,
            UUID generationId,
            Long expectedBoardRevision,
            String idempotencyKey,
            String reason,
            List<PublicationService.Assignment> mainLines) {
        public PublicationRequest {
            mainLines = mainLines == null ? List.of() : List.copyOf(mainLines);
        }
    }

    private static void requireOwnerOfMainLines(Caller caller, PublicationRequest request) {
        if (!request.mainLines().isEmpty()) {
            caller.require("main-lines:write");
        }
    }

    @PostMapping("/publications")
    public PublicationService.Receipt publish(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody PublicationRequest request) {
        caller.require("publications:write");
        requireOwnerOfMainLines(caller, request);
        Scope scope = caller.scope(request.tenantId(), request.bookId());
        return publications.publish(new PublicationService.Command(
                scope,
                request.generationId(),
                request.expectedBoardRevision(),
                caller.name(),
                request.idempotencyKey(),
                request.reason(),
                request.mainLines()));
    }

    @PostMapping("/publications/withdrawals")
    public PublicationService.Receipt withdraw(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody PublicationRequest request) {
        caller.require("publications:write");
        requireOwnerOfMainLines(caller, request);
        Scope scope = caller.scope(request.tenantId(), request.bookId());
        return publications.withdraw(new PublicationService.Command(
                scope,
                request.generationId(),
                request.expectedBoardRevision(),
                caller.name(),
                request.idempotencyKey(),
                request.reason(),
                request.mainLines()));
    }

    @GetMapping("/offers/{marketId}")
    public PublicationService.View offer(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID marketId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam UUID profileId) {
        caller.require("board:read");
        return publications.view(caller.scope(tenantId, bookId), profileId, marketId);
    }
}
