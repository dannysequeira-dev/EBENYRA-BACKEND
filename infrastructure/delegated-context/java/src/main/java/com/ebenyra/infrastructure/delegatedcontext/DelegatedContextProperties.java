package com.ebenyra.infrastructure.delegatedcontext;

import java.net.URI;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param audience the name of this service
 * @param epochFloor the lowest epoch of S02 that is accepted
 * @param presenters the delegating callers, each with the ceiling of what a context may give through it
 */
@ConfigurationProperties("ebenyra.delegated-context")
public record DelegatedContextProperties(
        String audience, long epochFloor, URI jwksUrl, String jwksToken, Map<String, Presenter> presenters) {

    public record Presenter(List<String> permissions) {
        public Presenter {
            permissions = permissions == null ? List.of() : List.copyOf(permissions);
        }
    }

    public DelegatedContextProperties {
        presenters = presenters == null ? Map.of() : Map.copyOf(presenters);
        if (audience == null || audience.isBlank() || epochFloor < 1 || jwksUrl == null || jwksToken == null) {
            throw new IllegalStateException(
                    "ebenyra.delegated-context needs audience, epoch-floor, jwks-url and jwks-token");
        }
    }
}
