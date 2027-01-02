package com.ebenyra.infrastructure.edgeauthentication;

/** Who a route of the edge is for. The audience decides the host and the only credential that is read. */
public enum EdgeAudience {
    PLAYER,
    STAFF,
    PARTNER
}
