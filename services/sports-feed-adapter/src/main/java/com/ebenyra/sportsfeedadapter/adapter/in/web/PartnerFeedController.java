package com.ebenyra.sportsfeedadapter.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.sportsfeedadapter.application.FeedService;
import com.ebenyra.sportsfeedadapter.domain.Proposal;
import com.ebenyra.sportsfeedadapter.domain.ProviderMessage;
import com.ebenyra.sportsfeedadapter.domain.Receipt;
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

/**
 * The partner contract, version 1. The provider is the authenticated machine: a message may only name its own
 * identity, and only the books its credential covers.
 */
@RestController
@RequestMapping("/v1/partner/odds")
public class PartnerFeedController {

    private static final String PUSH = "odds:push";

    private final FeedService feed;

    public PartnerFeedController(FeedService feed) {
        this.feed = feed;
    }

    public record SnapshotRequest(UUID tenantId, UUID bookId, Long watermark, List<ProviderMessage> proposals) {
        public SnapshotRequest {
            proposals = proposals == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(proposals));
        }

        @Override
        public List<ProviderMessage> proposals() {
            return Collections.unmodifiableList(proposals);
        }
    }

    @PostMapping("/proposals")
    public FeedService.Answer propose(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody ProviderMessage message) {
        caller.require(PUSH);
        Scope scope = caller.scope(message.tenantId(), message.bookId());
        return feed.submit(scope, own(caller, scope, message));
    }

    @PostMapping("/snapshots")
    public List<FeedService.Answer> snapshot(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody SnapshotRequest request) {
        caller.require(PUSH);
        Scope scope = caller.scope(request.tenantId(), request.bookId());
        if (request.watermark() == null) {
            throw Problem.invalid("INVALID_SNAPSHOT", "A snapshot states its watermark");
        }
        List<Proposal> proposals = request.proposals().stream()
                .map(message -> own(caller, scope, message))
                .toList();
        return feed.snapshot(scope, caller.name(), request.watermark(), proposals);
    }

    @GetMapping("/proposals/{receiptId}")
    public Receipt status(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID receiptId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require(PUSH);
        return feed.receipt(caller.scope(tenantId, bookId), caller.name(), receiptId);
    }

    @GetMapping("/streams/{streamId}")
    public FeedService.Health health(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String streamId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require(PUSH);
        return feed.health(caller.scope(tenantId, bookId), caller.name(), streamId);
    }

    private static Proposal own(Caller caller, Scope scope, ProviderMessage message) {
        if (message == null) {
            throw Problem.invalid("INVALID_PROPOSAL", "A proposal is required");
        }
        if (!caller.name().equals(message.providerId()) || !message.names(scope)) {
            throw Problem.forbidden();
        }
        return message.proposal();
    }
}
