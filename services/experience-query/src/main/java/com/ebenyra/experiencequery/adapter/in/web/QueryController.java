package com.ebenyra.experiencequery.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.QueryService;
import com.ebenyra.experiencequery.domain.MarketGroups;
import com.ebenyra.infrastructure.platform.Caller;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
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
    private final MeterRegistry meters;

    /** @param nextCursor where the next page starts, null on the last page */
    public record Page(
            List<QueryService.Event> data,
            String nextCursor,
            long projectionGeneration,
            String streamCursor,
            Instant asOf) {
        public Page {
            data = List.copyOf(data);
        }
    }

    /** @param streamCursor from where changes are followed; of several pages, follow from the first one's */
    public record MarketsPage(
            UUID eventId, long boardRevision, List<QueryService.Market> data, String nextCursor, String streamCursor) {
        public MarketsPage {
            data = List.copyOf(data);
        }
    }

    public QueryController(QueryService queries, MeterRegistry meters) {
        this.queries = queries;
        this.meters = meters;
    }

    @GetMapping
    public Page events(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(defaultValue = "ALL") QueryService.View view,
            @RequestParam(required = false) UUID sportId,
            @RequestParam(required = false) UUID competitionId,
            @RequestParam(required = false) UUID seasonId,
            @RequestParam(required = false) Instant startFrom,
            @RequestParam(required = false) Instant startTo,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        caller.require("experience:read");
        Scope scope = caller.scope(tenantId, bookId);
        for (Instant bound : new Instant[] {startFrom, startTo}) {
            if (bound != null && !Cursor.storable(bound)) {
                throw Problem.invalid("INVALID_REQUEST", "A start bound lies between the years 1900 and 2200");
            }
        }
        var narrowing = new QueryService.Narrowing(sportId, competitionId, seasonId, startFrom, startTo);
        String query = scope.tenantId() + "/" + scope.bookId() + "/" + view + "/" + narrowing;
        var events = queries.events(scope, view, narrowing, Cursor.read(cursor, query), limit);
        return new Page(
                events.data(),
                Cursor.write(query, events.next()),
                events.projectionGeneration(),
                StreamCursor.write(scope, events.position()),
                events.asOf());
    }

    @GetMapping("/{eventId}")
    public QueryService.Event event(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID eventId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require("experience:read");
        return queries.event(caller.scope(tenantId, bookId), eventId);
    }

    @GetMapping("/{eventId}/markets")
    public MarketsPage markets(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID eventId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(defaultValue = "ALL") String group,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit) {
        caller.require("experience:read");
        Scope scope = caller.scope(tenantId, bookId);
        var page = queries.markets(scope, eventId, group(group), cursor, limit);
        // How often a market that no entry places elsewhere is served: a sign of a template still to be configured.
        page.data().stream()
                .filter(market -> market.group() == MarketGroups.Group.OTHER)
                .forEach(market ->
                        meters.counter("ebenyra.experience.markets.other").increment());
        return new MarketsPage(
                page.eventId(),
                page.boardRevision(),
                page.data(),
                page.nextCursor(),
                StreamCursor.write(scope, page.position()));
    }

    /** Null stands for ALL. */
    private static MarketGroups.Group group(String name) {
        if ("ALL".equals(name)) {
            return null;
        }
        return Arrays.stream(MarketGroups.Group.values())
                .filter(group -> group.name().equals(name))
                .findFirst()
                .orElseThrow(() -> Problem.invalid("INVALID_REQUEST", "There is no such market group"));
    }
}
