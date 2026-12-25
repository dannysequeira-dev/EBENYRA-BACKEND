package com.ebenyra.marketpublication.adapter.in.web;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.marketpublication.application.PublicationService;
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

    public OfferController(PublicationService publications) {
        this.publications = publications;
    }

    public record PublicationRequest(
            UUID tenantId,
            UUID bookId,
            UUID generationId,
            Long expectedBoardRevision,
            String idempotencyKey,
            String reason) {}

    @PostMapping("/publications")
    public PublicationService.Receipt publish(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody PublicationRequest request) {
        caller.require("board:write");
        Scope scope = caller.scope(request.tenantId(), request.bookId());
        return publications.publish(new PublicationService.Command(
                scope,
                request.generationId(),
                request.expectedBoardRevision(),
                caller.name(),
                request.idempotencyKey(),
                request.reason()));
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
