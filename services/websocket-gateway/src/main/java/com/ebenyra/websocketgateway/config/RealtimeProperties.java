package com.ebenyra.websocketgateway.config;

import java.net.URI;
import java.time.Duration;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Where S35 is, who may connect, and the synthetic sandbox bounds. */
@ConfigurationProperties("ebenyra.realtime")
public record RealtimeProperties(
        URI experienceUrl,
        String token,
        Set<String> allowedOrigins,
        Duration deadline,
        int maxConnections,
        int maxPerBook) {
    public RealtimeProperties {
        allowedOrigins = allowedOrigins == null ? Set.of() : Set.copyOf(allowedOrigins);
        // The view reads the ticker for at most this many sessions of a book at once.
        if (maxPerBook > 200) {
            throw new IllegalArgumentException("At most 200 connections for each book");
        }
    }

    @Override
    public String toString() {
        return "RealtimeProperties[" + experienceUrl + "]";
    }
}
