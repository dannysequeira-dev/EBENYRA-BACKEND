package com.ebenyra.sportsfeedadapter.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.sportsfeedadapter.application.FeedService;
import com.ebenyra.sportsfeedadapter.domain.FeedMapping;
import com.ebenyra.sportsfeedadapter.domain.Receipt;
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

/** Internal API: mappings are registered by operations, and accepted proposals are read by trading. */
@RestController
@RequestMapping("/internal/v1/feed")
public class FeedController {

    private final FeedService feed;

    public FeedController(FeedService feed) {
        this.feed = feed;
    }

    public record MappingRequest(UUID tenantId, UUID bookId, String reason, FeedMapping mapping) {}

    public record Proposals(List<Receipt> proposals) {
        public Proposals {
            proposals = List.copyOf(proposals);
        }
    }

    @PostMapping("/mappings")
    public FeedMapping register(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody MappingRequest request) {
        caller.require("feed:map");
        Scope scope = caller.scope(request.tenantId(), request.bookId());
        if (request.mapping() == null) {
            throw Problem.invalid("INVALID_REQUEST", "A mapping is required");
        }
        return feed.register(scope, request.mapping(), caller.name(), request.reason());
    }

    @GetMapping("/markets/{marketId}/proposals")
    public Proposals current(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID marketId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require("feed:read");
        return new Proposals(feed.current(caller.scope(tenantId, bookId), marketId));
    }

    @GetMapping("/markets/{marketId}/line-proposals")
    public Proposals currentLines(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID marketId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require("feed:read");
        return new Proposals(feed.currentLines(caller.scope(tenantId, bookId), marketId));
    }

    @GetMapping("/providers/{providerId}/streams/{streamId}")
    public FeedService.Health health(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String providerId,
            @PathVariable String streamId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require("feed:read");
        return feed.health(caller.scope(tenantId, bookId), providerId, streamId);
    }

    @GetMapping("/proposals/{receiptId}")
    public Receipt receipt(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID receiptId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require("feed:read");
        return feed.receipt(caller.scope(tenantId, bookId), null, receiptId);
    }
}
