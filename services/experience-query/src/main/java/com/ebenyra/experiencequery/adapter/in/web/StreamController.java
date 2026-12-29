package com.ebenyra.experiencequery.adapter.in.web;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.QueryService;
import com.ebenyra.experiencequery.application.SessionService;
import com.ebenyra.experiencequery.application.StreamService;
import com.ebenyra.experiencequery.domain.RealtimeSession;
import com.ebenyra.infrastructure.platform.Caller;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * What changed in a book's view since a position, for the service that keeps live clients informed. It reads on behalf
 * of a session only: the book is the session's, and a session that expired or was revoked reads nothing.
 */
@RestController
@RequestMapping("/internal/v1/stream")
public class StreamController {

    private static final int MAX_WATCHED_MARKETS = 100;

    private final StreamService stream;
    private final SessionService sessions;

    /** @param resnapshot read the view again, then go on from {@code cursor} */
    public record Changes(boolean resnapshot, List<StreamService.Change> changes, String cursor, Instant asOf) {
        public Changes {
            changes = List.copyOf(changes);
        }
    }

    private final QueryService queries;

    public StreamController(StreamService stream, SessionService sessions, QueryService queries) {
        this.queries = queries;
        this.stream = stream;
        this.sessions = sessions;
    }

    /** The markets of an event with their prices, as the player of the session reads them, for a live watch. */
    @GetMapping("/events/{eventId}/markets")
    public QueryController.MarketsPage markets(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable UUID eventId, @RequestParam UUID session) {
        caller.require("stream:read");
        var live = sessions.require(session, RealtimeSession.Audience.PLAYER).scope();
        Scope scope = caller.scope(live.tenantId(), live.bookId());
        var markets = queries.markets(scope, eventId, "ALL", null, MAX_WATCHED_MARKETS);
        // Of more markets than one page holds, the rest is read over HTTP from nextCursor.
        return new QueryController.MarketsPage(
                markets.eventId(),
                markets.boardRevision(),
                markets.data(),
                markets.nextCursor(),
                markets.position() == null ? null : StreamCursor.write(scope, markets.position()),
                markets.asOf(),
                markets.freshness());
    }

    @GetMapping
    public Changes changes(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID session,
            @RequestParam String cursor) {
        caller.require("stream:read");
        var live = sessions.require(session, RealtimeSession.Audience.PLAYER).scope();
        Scope scope = caller.scope(live.tenantId(), live.bookId());
        var changes = stream.since(scope, StreamCursor.read(scope, cursor));
        return new Changes(
                changes.resnapshot(), changes.changes(), StreamCursor.write(scope, changes.next()), changes.asOf());
    }
}
