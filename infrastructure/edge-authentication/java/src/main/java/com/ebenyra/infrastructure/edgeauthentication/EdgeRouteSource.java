package com.ebenyra.infrastructure.edgeauthentication;

/** The route table of the gateway, which the gateway states and the edge filter reads once at the start. */
public interface EdgeRouteSource {
    EdgeRoutes routes();
}
