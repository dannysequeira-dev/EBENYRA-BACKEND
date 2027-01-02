package com.ebenyra.apigateway.adapter.in.web;

import com.ebenyra.apigateway.domain.EdgeOperation;
import com.ebenyra.apigateway.domain.EdgeOperations;
import com.ebenyra.apigateway.domain.Routes;
import com.ebenyra.infrastructure.edgeauthentication.EdgeAudience;
import com.ebenyra.infrastructure.edgeauthentication.EdgeAuthentication;
import com.ebenyra.infrastructure.edgeauthentication.EdgeRoute;
import com.ebenyra.infrastructure.edgeauthentication.EdgeRouteSource;
import com.ebenyra.infrastructure.edgeauthentication.EdgeRoutes;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Every route of the gateway with how it is authenticated. The legacy routes keep their workload tokens and exist only
 * where plain HTTP is allowed, which is the mark of an isolated sandbox.
 */
public final class GatewayRouteSource implements EdgeRouteSource {

    private final String staffHost;
    private final String partnerHost;
    private final boolean legacyAllowed;

    private final Set<String> delegated;

    /** @param delegated the route groups that people use; the others keep their workload tokens */
    public GatewayRouteSource(String staffHost, String partnerHost, boolean legacyAllowed, Set<String> delegated) {
        if (!RouteGroups.NAMES.containsAll(delegated)) {
            throw new IllegalStateException("The delegated route groups are " + RouteGroups.NAMES);
        }
        this.delegated = Set.copyOf(delegated);
        this.staffHost = staffHost == null ? "" : staffHost;
        this.partnerHost = partnerHost == null ? "" : partnerHost;
        this.legacyAllowed = legacyAllowed;
    }

    @Override
    public EdgeRoutes routes() {
        List<EdgeRoute> routes = new ArrayList<>();
        for (EdgeOperation operation : EdgeOperations.all()) {
            String group = RouteGroups.of(operation);
            if (group != null && !delegated.contains(group)) {
                continue;
            }
            routes.add(new EdgeRoute(
                    operation.method(),
                    operation.pattern(),
                    EdgeAudience.valueOf(operation.audience().name()),
                    EdgeAuthentication.valueOf(operation.door().name())));
        }
        for (var legacy : Routes.all()) {
            if (delegated.contains(RouteGroups.of(legacy))) {
                continue;
            }
            routes.add(new EdgeRoute(
                    legacy.method(),
                    Routes.pattern(legacy),
                    audience(legacy.permission()),
                    EdgeAuthentication.WORKLOAD));
        }
        return new EdgeRoutes(routes, staffHost, partnerHost, legacyAllowed);
    }

    private static EdgeAudience audience(String permission) {
        return switch (permission) {
            case Routes.PLAYER -> EdgeAudience.PLAYER;
            case Routes.STAFF -> EdgeAudience.STAFF;
            default -> EdgeAudience.PARTNER;
        };
    }
}
