package com.ebenyra.marketpublication.config;

import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.marketpublication.adapter.in.web.TakedownAlarm;
import java.util.Set;

/**
 * What a takedown credential may be (D012-22): it reads the board and takes off, in at most one tenant and book, and it
 * expires. A violation stops the service.
 */
final class TakedownCredentials {

    private static final Set<String> ALLOWED = Set.of("board:read", "board:withdraw");

    private TakedownCredentials() {}

    static void require(ServiceAuthProperties callers) {
        callers.callers().forEach((name, client) -> {
            if (name.startsWith(TakedownAlarm.PREFIX)
                    && (!ALLOWED.containsAll(client.permissions())
                            || client.allScopes()
                            || client.scopes().size() > 1
                            || client.expiresAt() == null)) {
                throw new IllegalStateException("Caller " + name
                        + " is a takedown credential: board:read and board:withdraw only, one book, with an expiry");
            }
        });
    }
}
