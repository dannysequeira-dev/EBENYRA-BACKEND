package com.ebenyra.infrastructure.edgeauthentication;

import java.util.List;

/**
 * The route table of the gateway and its two fixed hosts.
 *
 * @param staffHost the one host of the staff audience; blank leaves every staff route of the edge closed
 * @param partnerHost the one host of the partner audience, or blank
 * @param legacyAllowed whether routes with a workload bearer token may exist: sandboxes only
 */
public record EdgeRoutes(List<EdgeRoute> routes, String staffHost, String partnerHost, boolean legacyAllowed) {
    public EdgeRoutes {
        routes = List.copyOf(routes);
    }
}
