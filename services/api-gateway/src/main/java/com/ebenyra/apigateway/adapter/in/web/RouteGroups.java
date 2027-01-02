package com.ebenyra.apigateway.adapter.in.web;

import com.ebenyra.apigateway.domain.EdgeOperation;
import com.ebenyra.apigateway.domain.EdgeOperations;
import com.ebenyra.apigateway.domain.Route;
import com.ebenyra.apigateway.domain.Routes;
import java.util.Set;

/**
 * The groups of routes that change from workload tokens to people one at a time. A route without a group has only one
 * mode. Live sessions and streams stay with workload tokens until C5a.
 */
final class RouteGroups {

    static final String BOARD = "board";
    static final String EXPERIENCE = "experience";
    static final String TICKER = "ticker";
    static final String TRADING = "trading";
    static final Set<String> NAMES = Set.of(BOARD, EXPERIENCE, TICKER, TRADING);

    private RouteGroups() {}

    static String of(EdgeOperation operation) {
        return switch (operation.upstream()) {
            case EdgeOperations.BOARD -> BOARD;
            case EdgeOperations.TRADING -> TRADING;
            case EdgeOperations.READS -> operation.audience() == EdgeOperation.Audience.STAFF ? TICKER : EXPERIENCE;
            default -> null;
        };
    }

    static String of(Route route) {
        if (Routes.PUBLICATION.equals(route.upstream())) {
            return BOARD;
        }
        if (Routes.TRADING.equals(route.upstream())) {
            return TRADING;
        }
        if (!Routes.EXPERIENCE.equals(route.upstream()) || route.path().contains("/realtime/")) {
            return "";
        }
        return route.path().endsWith("/trading/ticker") ? TICKER : EXPERIENCE;
    }
}
