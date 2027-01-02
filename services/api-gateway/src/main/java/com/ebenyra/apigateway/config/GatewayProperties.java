package com.ebenyra.apigateway.config;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Where the services behind the gateway are, and its synthetic sandbox bounds. */
@ConfigurationProperties("ebenyra.gateway")
public record GatewayProperties(
        Map<String, URI> upstreams,
        Duration deadline,
        int perSecond,
        int inFlight,
        int perCaller,
        int perUpstream,
        Edge edge) {

    /** A service behind the routes of people: its address and the gateway's own credential for it. */
    public record Peer(URI url, String token) {
        public boolean configured() {
            return url != null && !url.toString().isBlank() && token != null && !token.isBlank();
        }

        @Override
        public String toString() {
            return "Peer[" + url + "]";
        }
    }

    /**
     * @param staffHost the fixed host of the staff audience; blank closes every staff route of people
     * @param partnerHost the fixed host of the partner audience
     */
    public record Edge(
            String staffHost,
            String partnerHost,
            Peer identity,
            Peer tenancyPolicy,
            Peer playerAccount,
            Peer marketPublication,
            Peer experienceQuery,
            Peer tradingOperations,
            Set<String> delegatedGroups,
            Duration identityDeadline,
            Duration ownerDeadline,
            int perTenant,
            int perBook,
            int tenantPerSecond,
            int bookPerSecond) {
        public Edge {
            delegatedGroups = delegatedGroups == null ? Set.of() : Set.copyOf(delegatedGroups);
        }
    }

    public GatewayProperties {
        upstreams = upstreams == null ? Map.of() : Map.copyOf(upstreams);
    }
}
