package com.ebenyra.apigateway.config;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Where the services behind the gateway are, and its synthetic sandbox bounds. */
@ConfigurationProperties("ebenyra.gateway")
public record GatewayProperties(
        Map<String, URI> upstreams, Duration deadline, int perSecond, int inFlight, int perCaller, int perUpstream) {
    public GatewayProperties {
        upstreams = upstreams == null ? Map.of() : Map.copyOf(upstreams);
    }
}
