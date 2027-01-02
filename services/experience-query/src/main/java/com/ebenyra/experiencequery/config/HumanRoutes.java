package com.ebenyra.experiencequery.config;

import com.ebenyra.infrastructure.delegatedcontext.DelegatedRoute;
import java.util.List;
import java.util.stream.Stream;

/**
 * The reads that a person, or an anonymous visitor where the book allows it, may make through a delegating caller
 * (ADR-030). A route that is not listed is refused to it; live sessions and streams stay routes of workloads until C5a.
 */
public final class HumanRoutes {

    private HumanRoutes() {}

    public static List<DelegatedRoute> all() {
        return Stream.of(
                        "/v1/events",
                        "/v1/events/{id}",
                        "/v1/events/{id}/markets",
                        "/v1/markets/{id}/prices",
                        "/v1/sports/navigation",
                        "/v1/sports/{id}/competitions",
                        "/v1/competitions/{id}/seasons",
                        "/v1/staff/trading/ticker")
                .map(path -> DelegatedRoute.read("GET", path))
                .toList();
    }
}
