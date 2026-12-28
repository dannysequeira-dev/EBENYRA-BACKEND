package com.ebenyra.sportsfeedadapter.config;

import java.net.URI;
import java.time.Duration;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param maxLifetime the longest a proposal may live
 * @param maxSkew how far in the future it may have been observed
 * @param quota accepted messages of one provider in one book per minute
 */
@ConfigurationProperties("ebenyra.feed")
public record FeedProperties(Duration maxLifetime, Duration maxSkew, int quota, Owner markets, Pull pull) {

    public record Owner(URI url, String token) {}

    public record Pull(
            boolean enabled,
            URI url,
            String token,
            String providerId,
            String streamId,
            UUID tenantId,
            UUID bookId,
            Protocol protocol) {}

    /** How the configured provider is pulled; server-sent events when none is named. */
    public enum Protocol {
        SSE,
        WEBSOCKET
    }
}
