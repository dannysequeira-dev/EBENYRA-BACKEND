package com.ebenyra.tradingoperations.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Following, and the feed owner it polls with this service's read-only credential.
 *
 * @param rulesPerPass how many rules one pass takes at most
 */
@ConfigurationProperties("ebenyra.following")
public record FollowingProperties(
        URI feedUrl,
        String feedToken,
        @DefaultValue("50") int rulesPerPass,
        @DefaultValue("24h") Duration longestLock,
        @DefaultValue("24h") Duration longestRule) {

    public FollowingProperties {
        if (rulesPerPass < 1 || !longestLock.isPositive() || !longestRule.isPositive()) {
            throw new IllegalStateException("Following needs a positive batch size and positive bounds");
        }
    }
}
