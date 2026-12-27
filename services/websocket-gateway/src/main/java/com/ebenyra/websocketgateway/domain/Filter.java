package com.ebenyra.websocketgateway.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.List;
import java.util.Set;

/**
 * What a subscription watches in the book of its session. A null field does not narrow.
 *
 * @param channel sports.navigation, events.board or event.markets
 */
public record Filter(
        String channel, String view, String sportId, String competitionId, String seasonId, String eventId) {

    public static final String NAVIGATION = "sports.navigation";
    public static final String BOARD = "events.board";
    public static final String MARKETS = "event.markets";

    public Filter {
        if (!Set.of(NAVIGATION, BOARD, MARKETS).contains(channel == null ? "" : channel)
                || MARKETS.equals(channel) != (eventId != null)
                || view != null && !Set.of("ALL", "UPCOMING", "LIVE").contains(view)) {
            throw Problem.invalid("INVALID_SUBSCRIPTION", "Unknown channel or filter");
        }
    }

    /**
     * The changes this subscription is told. On the board an event that no longer matches is told as gone, because it
     * may have matched before. Events of another market watch are left out.
     */
    public List<Change> select(List<Change> changes) {
        return switch (channel) {
            case MARKETS ->
                changes.stream()
                        .filter(change -> eventId.equals(change.eventId()))
                        .toList();
            case BOARD ->
                changes.stream()
                        .map(change -> matches(change) ? change : change.gone())
                        .toList();
            default -> changes;
        };
    }

    private boolean matches(Change change) {
        return change.event() != null
                && (view == null
                        || "ALL".equals(view)
                        || ("LIVE".equals(view) ? "IN_PROGRESS" : "SCHEDULED").equals(change.status()))
                && (sportId == null || sportId.equals(change.sportId()))
                && (competitionId == null || competitionId.equals(change.competitionId()))
                && (seasonId == null || seasonId.equals(change.seasonId()));
    }
}
