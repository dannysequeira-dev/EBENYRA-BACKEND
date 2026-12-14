package com.ebenyra.infrastructure.platform;

import java.util.Set;

/**
 * Startup rules about which permissions a configured credential may combine. A violation stops the
 * service, so a dangerous grant cannot be introduced by configuration alone.
 */
public final class CallerPolicy {

    private CallerPolicy() {}

    /** The permissions may only be held by a credential bound to explicit tenant and book scopes. */
    public static void requireExplicitScopes(ServiceAuthProperties properties, Set<String> permissions) {
        properties.callers().forEach((name, client) -> {
            if (client.allScopes() && client.permissions().stream().anyMatch(permissions::contains)) {
                throw new IllegalStateException(
                        "Caller " + name + " holds a sensitive permission and must list explicit scopes");
            }
        });
    }

    /** Maker and checker: one credential must never be able to both request and approve. */
    public static void requireSeparation(ServiceAuthProperties properties, String request, String approve) {
        properties.callers().forEach((name, client) -> {
            if (client.permissions().contains(request) && client.permissions().contains(approve)) {
                throw new IllegalStateException(
                        "Caller " + name + " must not hold both " + request + " and " + approve);
            }
        });
    }
}
