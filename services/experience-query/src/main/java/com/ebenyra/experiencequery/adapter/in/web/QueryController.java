package com.ebenyra.experiencequery.adapter.in.web;

import com.ebenyra.experiencequery.application.QueryService;
import com.ebenyra.infrastructure.platform.Caller;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Player reads of one book, from the projection only. */
@RestController
@RequestMapping("/v1/events")
public class QueryController {

    private final QueryService queries;

    public QueryController(QueryService queries) {
        this.queries = queries;
    }

    @GetMapping
    public QueryService.Events events(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(defaultValue = "ALL") QueryService.View view,
            @RequestParam(required = false) UUID after,
            @RequestParam(defaultValue = "20") int limit) {
        caller.require("experience:read");
        return queries.events(caller.scope(tenantId, bookId), view, after, limit);
    }

    @GetMapping("/{eventId}/markets")
    public QueryService.Markets markets(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID eventId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require("experience:read");
        return queries.markets(caller.scope(tenantId, bookId), eventId);
    }
}
