package com.ebenyra.apigateway.domain;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The whole of what the gateway forwards. What is not listed here does not exist from outside. */
public final class Routes {

    public static final String PLAYER = "gateway:player";
    public static final String STAFF = "gateway:staff";
    public static final String PARTNER = "gateway:partner";

    public static final String EXPERIENCE = "experience";
    public static final String TRADING = "trading";
    public static final String PUBLICATION = "publication";
    public static final String FEED = "feed";

    private static final List<Route> TABLE = List.of(
            new Route("POST", "/player/v1/realtime/sessions", PLAYER, EXPERIENCE, "/v1/realtime/sessions"),
            new Route(
                    "POST",
                    "/player/v1/realtime/sessions/{id}/revocation",
                    PLAYER,
                    EXPERIENCE,
                    "/v1/realtime/sessions/{id}/revocation"),
            new Route("POST", "/staff/v1/realtime/sessions", STAFF, EXPERIENCE, "/v1/staff/realtime/sessions"),
            new Route(
                    "POST",
                    "/staff/v1/realtime/sessions/{id}/revocation",
                    STAFF,
                    EXPERIENCE,
                    "/v1/staff/realtime/sessions/{id}/revocation"),
            new Route("GET", "/staff/v1/trading/ticker", STAFF, EXPERIENCE, "/v1/staff/trading/ticker"),
            new Route("GET", "/player/v1/events", PLAYER, EXPERIENCE, "/v1/events"),
            new Route("GET", "/player/v1/events/{id}", PLAYER, EXPERIENCE, "/v1/events/{id}"),
            new Route("GET", "/player/v1/events/{id}/markets", PLAYER, EXPERIENCE, "/v1/events/{id}/markets"),
            new Route("GET", "/player/v1/markets/{id}/prices", PLAYER, EXPERIENCE, "/v1/markets/{id}/prices"),
            new Route("GET", "/player/v1/sports/navigation", PLAYER, EXPERIENCE, "/v1/sports/navigation"),
            new Route("GET", "/player/v1/sports/{id}/competitions", PLAYER, EXPERIENCE, "/v1/sports/{id}/competitions"),
            new Route(
                    "GET", "/player/v1/competitions/{id}/seasons", PLAYER, EXPERIENCE, "/v1/competitions/{id}/seasons"),
            new Route("POST", "/staff/v1/trading/instructions", STAFF, TRADING, "/internal/v1/trading/instructions"),
            new Route(
                    "GET",
                    "/staff/v1/trading/instructions/{id}",
                    STAFF,
                    TRADING,
                    "/internal/v1/trading/instructions/{id}"),
            new Route("GET", "/staff/v1/trading/history", STAFF, TRADING, "/internal/v1/trading/history"),
            new Route("GET", "/staff/v1/trading/main-lines", STAFF, TRADING, "/internal/v1/trading/main-lines"),
            new Route("GET", "/staff/v1/trading/line-profiles", STAFF, TRADING, "/internal/v1/trading/line-profiles"),
            new Route("POST", "/staff/v1/trading/line-profiles", STAFF, TRADING, "/internal/v1/trading/line-profiles"),
            new Route("GET", "/staff/v1/trading/locks", STAFF, TRADING, "/internal/v1/trading/locks"),
            new Route("POST", "/staff/v1/trading/locks", STAFF, TRADING, "/internal/v1/trading/locks"),
            new Route("GET", "/staff/v1/trading/follow-rules", STAFF, TRADING, "/internal/v1/trading/follow-rules"),
            new Route("POST", "/staff/v1/trading/follow-rules", STAFF, TRADING, "/internal/v1/trading/follow-rules"),
            new Route(
                    "GET",
                    "/staff/v1/trading/derivative-families",
                    STAFF,
                    TRADING,
                    "/internal/v1/trading/derivative-families"),
            new Route(
                    "POST",
                    "/staff/v1/trading/derivative-families",
                    STAFF,
                    TRADING,
                    "/internal/v1/trading/derivative-families"),
            new Route("GET", "/staff/v1/trading/suspensions", STAFF, TRADING, "/internal/v1/trading/suspensions"),
            new Route("POST", "/staff/v1/trading/suspensions", STAFF, TRADING, "/internal/v1/trading/suspensions"),
            new Route("GET", "/staff/v1/board/events/{id}", STAFF, PUBLICATION, "/internal/v1/board/events/{id}"),
            new Route("POST", "/staff/v1/board/events/{id}", STAFF, PUBLICATION, "/internal/v1/board/events/{id}"),
            new Route("GET", "/staff/v1/offers/{id}", STAFF, PUBLICATION, "/internal/v1/offers/{id}"),
            new Route("POST", "/staff/v1/offers/{id}", STAFF, PUBLICATION, "/internal/v1/offers/{id}"),
            new Route("POST", "/partner/v1/odds/proposals", PARTNER, FEED, "/v1/partner/odds/proposals"),
            new Route("POST", "/partner/v1/odds/snapshots", PARTNER, FEED, "/v1/partner/odds/snapshots"),
            new Route("GET", "/partner/v1/odds/proposals/{id}", PARTNER, FEED, "/v1/partner/odds/proposals/{id}"),
            new Route("GET", "/partner/v1/odds/streams/{name}", PARTNER, FEED, "/v1/partner/odds/streams/{name}"));

    private Routes() {}

    /** A route with the path of the service behind it, identifiers filled in. */
    public record Match(Route route, String target) {}

    public static List<Route> all() {
        return TABLE;
    }

    public static Pattern pattern(Route route) {
        return route.pattern();
    }

    public static Optional<Match> find(String method, String path) {
        for (Route route : TABLE) {
            Matcher matcher = route.pattern().matcher(path);
            if (route.method().equals(method) && matcher.matches()) {
                String target = matcher.groupCount() == 0
                        ? route.target()
                        : route.target().replaceAll("\\{(id|name)}", matcher.group(1));
                return Optional.of(new Match(route, target));
            }
        }
        return Optional.empty();
    }
}
