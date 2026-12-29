package com.ebenyra.experiencequery.adapter.in.web;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.QueryService;
import com.ebenyra.experiencequery.domain.Freshness;
import com.ebenyra.infrastructure.platform.Caller;
import java.time.Instant;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The current offer of one market, for a player of one book. */
@RestController
@RequestMapping("/v1/markets")
public class MarketController {

    private final QueryService queries;

    /** @param streamCursor from where changes are followed */
    public record PricePage(
            UUID eventId,
            long boardRevision,
            QueryService.Market data,
            String streamCursor,
            Instant asOf,
            Freshness freshness) {}

    public MarketController(QueryService queries) {
        this.queries = queries;
    }

    @GetMapping("/{marketId}/prices")
    public PricePage prices(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID marketId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require("experience:read");
        Scope scope = caller.scope(tenantId, bookId);
        var price = queries.price(scope, marketId);
        return new PricePage(
                price.eventId(),
                price.boardRevision(),
                price.data(),
                StreamCursor.write(scope, price.position()),
                price.asOf(),
                price.freshness());
    }
}
